// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

//! What guests may do in a room beyond listening: the host's settings and the buttons that a guest
//! sends to the host's app, which carries them out.

use crate::{
    client::{Client, broadcast},
    config::*,
    server::{
        AppResult, Server, current_room, decode, error, host_ready, require_host, require_owner,
        required,
    },
    state::RoomInner,
    validation::valid_track_id,
    wire::{DecodedRequest, pb},
};
use std::sync::Arc;

impl Server {
    pub(crate) async fn room_settings(
        &self,
        client: &Arc<Client>,
        request: &DecodedRequest,
    ) -> AppResult {
        const INVALID: &str = "Invalid room settings payload";
        let p: pb::RoomSettingsPayload = decode(request, INVALID)?;
        let settings = p
            .settings
            .ok_or_else(|| error("invalid_payload", INVALID))?;
        let room = current_room(client)?;
        let _gate = room.sync_gate.lock().await;
        let mut inner = room.inner.write();
        require_host(&inner, client, "Only the host can change the settings")?;
        require_owner(&inner)?;
        inner.settings = settings;
        inner.active_at = self.now_ms();
        self.mark_dirty(&room);
        let settings = Some(settings);
        broadcast(
            inner
                .online()
                .filter(|c| c.has_feature(FEATURE_ROOM_SETTINGS)),
            MSG_TYPE_ROOM_SETTINGS,
            &pb::RoomSettingsPayload { settings },
        );
        Ok(())
    }

    /// Passes a guest's button on to the host. The room changes when the host reports it.
    pub(crate) async fn guest_action(
        &self,
        client: &Arc<Client>,
        request: &DecodedRequest,
    ) -> AppResult {
        let p: pb::GuestActionPayload = decode(request, "Invalid guest action payload")?;
        let room = current_room(client)?;
        let _gate = room.sync_gate.lock().await;
        let mut inner = room.inner.write();
        let member = inner
            .seat_of(client)
            .ok_or_else(|| error("not_in_room", "You are not in a room"))?;
        if member.id == inner.host_id {
            return Err(error("not_guest", "The host controls the room directly"));
        }
        let p = checked(&inner, &member.id, p)?;
        let p = pb::GuestActionPayload {
            user_id: member.id.clone(),
            username: member.username.clone(),
            ..p
        };
        let host = inner
            .host()
            .filter(|host| !host.is_closed())
            .ok_or_else(|| error("host_unavailable", "The host is away"))?;
        if !host.has_feature(FEATURE_GUEST_ACTIONS) {
            return Err(error("not_supported", "The host's app cannot do this"));
        }
        host_ready(host)?;
        client.count_guest_action()?;
        host.send(MSG_TYPE_GUEST_ACTION, &p, 0);
        inner.active_at = self.now_ms();
        Ok(())
    }
}

/// The action with only the fields that belong to it, if this guest may ask for it now.
fn checked(
    inner: &RoomInner,
    guest: &str,
    p: pb::GuestActionPayload,
) -> AppResult<pb::GuestActionPayload> {
    required(&p.action, "missing_action", "Action is required")?;
    let on_queue = match p.action.as_str() {
        ACTION_PLAY | ACTION_PAUSE | ACTION_SEEK | ACTION_NEXT | ACTION_PREVIOUS => false,
        ACTION_MOVE | ACTION_REMOVE => true,
        action => return Err(error("unknown_action", format!("Unknown action: {action}"))),
    };
    if on_queue {
        required(&p.track_id, "missing_track_id", "Track ID is required")?;
    }
    for id in [&p.track_id, &p.before_id] {
        if !id.is_empty() && !valid_track_id(id) {
            return Err(error("invalid_track_id", "Track ID is invalid"));
        }
    }
    let own = p.action == ACTION_REMOVE
        && inner
            .state
            .queue
            .iter()
            .any(|track| track.id() == p.track_id && track.added_by() == guest);
    if !inner.settings.guests_control && !own {
        return Err(error("not_allowed", "The host has not allowed this"));
    }
    if !on_queue && !p.track_id.is_empty() && !inner.state.is_current(&p.track_id) {
        return Err(error("stale_track", "The room plays another track"));
    }
    if p.position < 0 {
        return Err(error("invalid_position", "Position cannot be negative"));
    }
    Ok(pb::GuestActionPayload {
        position: if p.action == ACTION_SEEK {
            p.position.min(MAX_TRACK_DURATION)
        } else {
            0
        },
        before_id: if p.action == ACTION_MOVE {
            p.before_id
        } else {
            String::new()
        },
        action: p.action,
        track_id: p.track_id,
        ..Default::default()
    })
}
