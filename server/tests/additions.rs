// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

//! What Spotishit adds to the protocol: guests who control, settings, ending a room, who added a
//! song, temporary hosts. PROTOCOL.md describes it.

mod common;

use common::*;
use metroserver::{
    client::Client,
    config::Config,
    policy::{UaPolicy, UaTier},
    server::{Room, Server},
    store::Store,
    wire::pb,
};
use std::sync::{Arc, atomic::Ordering};

const NEW: [&str; 3] = ["guest_actions", "room_settings", "end_room"];

async fn member(s: &Server, id: &str) -> Arc<Client> {
    let c = client(s, id, UaTier::Allow);
    let answer = negotiate(s, &c, &NEW).await;
    assert_eq!(answer.features, NEW);
    c
}
/// A room whose host and guest know every addition.
async fn new_room() -> Fixture {
    let s = server();
    let host = member(&s, "host").await;
    let host_token = create(&s, &host).await.session_token;
    let room = host.room().unwrap();
    let guest = member(&s, "guest").await;
    let guest_token = join(&s, &host, &guest, &room).await.session_token;
    Fixture {
        s,
        room,
        host,
        guest,
        host_token,
        guest_token,
    }
}
fn act(action: &str, track_id: &str) -> pb::GuestActionPayload {
    pb::GuestActionPayload {
        action: action.into(),
        track_id: track_id.into(),
        ..Default::default()
    }
}
async fn settings(s: &Server, c: &Arc<Client>, guests_control: bool, open_door: bool) {
    let settings = Some(pb::RoomSettings {
        guests_control,
        open_door,
    });
    send(s, c, "room_settings", pb::RoomSettingsPayload { settings }).await;
}
async fn plays(f: &Fixture, current: &str, queue: Vec<pb::TrackInfo>) {
    let p = pb::PlaybackActionPayload {
        action: "change_track".into(),
        track_info: Some(track(current)),
        queue,
        replace_queue: true,
        ..Default::default()
    };
    action(&f.s, &f.host, p).await;
    drain(&f.host);
    drain(&f.guest);
}
fn refusal(c: &Client) -> String {
    typed::<pb::ErrorPayload>(c, "error").code
}
fn away(room: &Room, id: &str) -> i64 {
    room.inner.read().member(id).unwrap().away_since().unwrap()
}

#[tokio::test]
async fn settings_reach_everyone_and_newcomers_and_only_the_host_changes_them() {
    let f = new_room().await;
    settings(&f.s, &f.guest, true, true).await;
    assert_eq!(refusal(&f.guest), "not_host");
    settings(&f.s, &f.host, true, false).await;
    for c in [&f.host, &f.guest] {
        let p: pb::RoomSettingsPayload = typed(c, "room_settings");
        assert_eq!(
            p.settings.unwrap(),
            pb::RoomSettings {
                guests_control: true,
                open_door: false
            }
        );
    }
    // An app that does not know the message is spared it, and reads the settings when it enters.
    let old = client(&f.s, "old", UaTier::Allow);
    let state = join(&f.s, &f.host, &old, &f.room).await.state.unwrap();
    assert!(state.settings.unwrap().guests_control);
    drain(&f.guest);
    settings(&f.s, &f.host, false, true).await;
    assert_eq!(drain(&f.guest), ["room_settings"]);
    assert!(old.take_message().is_none());
    send(
        &f.s,
        &f.host,
        "room_settings",
        pb::RoomSettingsPayload::default(),
    )
    .await;
    let p: pb::RoomSettingsPayload = typed(&f.host, "room_settings");
    assert_eq!(
        p.settings.unwrap(),
        pb::RoomSettings {
            guests_control: false,
            open_door: true
        }
    );
    assert_eq!(refusal(&f.host), "invalid_payload");
}

#[tokio::test]
async fn guests_control_only_when_the_host_allows_it() {
    let f = new_room().await;
    plays(&f, "a", vec![track("b"), track("c")]).await;
    for kind in [
        "play", "pause", "seek", "next", "previous", "move", "remove",
    ] {
        let target = if ["move", "remove"].contains(&kind) {
            "b"
        } else {
            "a"
        };
        send(&f.s, &f.guest, "guest_action", act(kind, target)).await;
        assert_eq!(refusal(&f.guest), "not_allowed", "{kind}");
        assert!(f.host.take_message().is_none());
    }
    settings(&f.s, &f.host, true, false).await;
    drain(&f.host);
    drain(&f.guest);
    for (kind, target) in [
        ("play", "a"),
        ("pause", ""),
        ("next", "a"),
        ("previous", "a"),
        ("move", "b"),
        ("remove", "c"),
    ] {
        let mine = pb::GuestActionPayload {
            user_id: "host".into(),
            username: "Anna".into(),
            position: 77,
            ..act(kind, target)
        };
        send(&f.s, &f.guest, "guest_action", mine).await;
        assert!(f.guest.take_message().is_none(), "{kind}");
        let p: pb::GuestActionPayload = typed(&f.host, "guest_action");
        assert_eq!(
            (p.action.as_str(), p.track_id.as_str(), p.position),
            (kind, target, 0)
        );
        // The server says who it was, whatever the guest wrote.
        assert_eq!(
            (p.user_id.as_str(), p.username.as_str()),
            ("guest", "Guest")
        );
    }
    // The room itself only changes when the host reports it.
    assert_eq!(
        ids(&f
            .room
            .inner
            .read()
            .state
            .queue
            .iter()
            .map(|t| t.info())
            .collect::<Vec<_>>()),
        ["b", "c"]
    );
}

#[tokio::test]
async fn guest_actions_are_checked_before_they_reach_the_host() {
    let f = new_room().await;
    plays(&f, "a", vec![track("b")]).await;
    settings(&f.s, &f.host, true, false).await;
    drain(&f.host);
    drain(&f.guest);
    let seek = |position| pb::GuestActionPayload {
        position,
        ..act("seek", "a")
    };
    let before = |before_id: &str| pb::GuestActionPayload {
        before_id: before_id.into(),
        ..act("move", "b")
    };
    for (p, code) in [
        (act("", ""), "missing_action"),
        (act("dance", "a"), "unknown_action"),
        // Two people press "next" at once: the second press meant the song that is over.
        (act("next", "z"), "stale_track"),
        (act("move", ""), "missing_track_id"),
        (act("remove", ""), "missing_track_id"),
        (act("remove", "a\nb"), "invalid_track_id"),
        (before("a\u{202e}b"), "invalid_track_id"),
        (seek(-1), "invalid_position"),
    ] {
        send(&f.s, &f.guest, "guest_action", p.clone()).await;
        assert_eq!(refusal(&f.guest), code, "{p:?}");
        f.guest.forget_limits();
    }
    raw(&f.s, &f.guest, "guest_action", [0xff]).await;
    assert_eq!(refusal(&f.guest), "invalid_payload");
    assert!(f.host.take_message().is_none());
    send(&f.s, &f.guest, "guest_action", seek(i64::MAX)).await;
    assert_eq!(
        typed::<pb::GuestActionPayload>(&f.host, "guest_action").position,
        86_400_000
    );
    send(&f.s, &f.guest, "guest_action", before("a")).await;
    assert_eq!(
        typed::<pb::GuestActionPayload>(&f.host, "guest_action").before_id,
        "a"
    );
    send(&f.s, &f.host, "guest_action", act("next", "a")).await;
    assert_eq!(refusal(&f.host), "not_guest");
    let outside = member(&f.s, "outside").await;
    send(&f.s, &outside, "guest_action", act("next", "a")).await;
    assert_eq!(refusal(&outside), "not_in_room");
}

#[tokio::test]
async fn a_guest_action_needs_a_host_that_is_there_and_understands_it() {
    let s = server();
    let host = client(&s, "host", UaTier::Allow);
    create(&s, &host).await;
    let room = host.room().unwrap();
    let guest = member(&s, "guest").await;
    join(&s, &host, &guest, &room).await;
    settings(&s, &host, true, false).await;
    drain(&guest);
    send(&s, &guest, "guest_action", act("next", "")).await;
    assert_eq!(refusal(&guest), "not_supported");
    s.remove_client(&host).await;
    drain(&guest);
    send(&s, &guest, "guest_action", act("next", "")).await;
    assert_eq!(refusal(&guest), "host_unavailable");
}

#[tokio::test]
async fn guests_may_always_remove_the_songs_they_added() {
    let f = new_room().await;
    let third = member(&f.s, "third").await;
    join(&f.s, &f.host, &third, &f.room).await;
    // What a guest claims about who adds the song does not count.
    let claimed = pb::TrackInfo {
        suggested_by: "Anna".into(),
        added_by: "host".into(),
        ..track("mine")
    };
    send(
        &f.s,
        &f.guest,
        "suggest_track",
        pb::SuggestTrackPayload {
            track_info: Some(claimed),
        },
    )
    .await;
    let p: pb::SuggestionReceivedPayload = typed(&f.host, "suggestion_received");
    let song = p.track_info.unwrap();
    assert_eq!(
        (song.suggested_by.as_str(), song.added_by.as_str()),
        ("Guest", "guest")
    );
    // The host's app has placed it where it wants it, and says so.
    let queue = vec![track("first"), song, track("last")];
    action(
        &f.s,
        &f.host,
        pb::PlaybackActionPayload {
            action: "sync_queue".into(),
            queue,
            ..Default::default()
        },
    )
    .await;
    let heard: pb::PlaybackActionPayload = typed(&third, "sync_playback");
    assert_eq!(
        (
            heard.queue[1].suggested_by.as_str(),
            heard.queue[1].added_by.as_str()
        ),
        ("Guest", "guest")
    );
    let revision = f.room.inner.read().state.revision;
    drain(&f.guest);
    drain(&f.host);
    send(
        &f.s,
        &f.host,
        "approve_suggestion",
        pb::ApproveSuggestionPayload {
            suggestion_id: p.suggestion_id.clone(),
            placed: true,
        },
    )
    .await;
    assert!(f.host.take_message().is_none());
    let told: pb::SuggestionApprovedPayload = typed(&f.guest, "suggestion_approved");
    assert_eq!(
        (told.suggestion_id, told.track_info.unwrap().id),
        (p.suggestion_id, "mine".into())
    );
    assert_eq!(f.room.inner.read().state.revision, revision);
    assert_eq!(f.room.inner.read().state.queue.len(), 3);
    assert!(f.room.inner.read().suggestions.is_empty());

    for (who, song, allowed) in [
        (&f.guest, "mine", true),
        (&f.guest, "first", false),
        (&third, "mine", false),
        (&f.guest, "nowhere", false),
    ] {
        drain(who);
        send(&f.s, who, "guest_action", act("remove", song)).await;
        if allowed {
            let p: pb::GuestActionPayload = typed(&f.host, "guest_action");
            assert_eq!((p.track_id.as_str(), p.user_id.as_str()), (song, "guest"));
        } else {
            assert_eq!(refusal(who), "not_allowed");
        }
    }
}

#[tokio::test]
async fn a_song_that_the_server_places_says_who_added_it() {
    let f = new_room().await;
    suggest(&f.s, &f.guest, "mine").await;
    let p: pb::SuggestionReceivedPayload = typed(&f.host, "suggestion_received");
    send(
        &f.s,
        &f.host,
        "approve_suggestion",
        pb::ApproveSuggestionPayload {
            suggestion_id: p.suggestion_id,
            placed: false,
        },
    )
    .await;
    let p: pb::PlaybackActionPayload = typed(&f.guest, "sync_playback");
    assert_eq!(
        (p.action.as_str(), p.queue[0].added_by.as_str()),
        ("queue_add", "guest")
    );
}

#[tokio::test]
async fn only_the_host_ends_the_room_for_everyone() {
    let f = new_room().await;
    let waiting = member(&f.s, "waiting").await;
    ask_to_join(&f.s, &waiting, &f.room).await;
    drain(&f.host);
    let end = pb::LeaveRoomPayload { end_for_all: true };
    send(&f.s, &f.guest, "leave_room", end).await;
    assert_eq!(refusal(&f.guest), "not_host");
    assert!(f.guest.room().is_some());
    send(&f.s, &f.host, "leave_room", end).await;
    for c in [&f.host, &f.guest] {
        assert_eq!(typed::<pb::KickedPayload>(c, "kicked").code, "ended");
        assert!(c.room().is_none() && c.take_message().is_none());
    }
    assert_eq!(
        typed::<pb::JoinRejectedPayload>(&waiting, "join_rejected").code,
        "ended"
    );
    assert!(waiting.pending_room().is_none());
    let registry = f.s.registry.read();
    assert!(registry.rooms.is_empty() && registry.tokens.is_empty());
}

#[tokio::test]
async fn every_end_says_why() {
    let f = new_room().await;
    let waiting = member(&f.s, "waiting").await;
    ask_to_join(&f.s, &waiting, &f.room).await;
    let reject = pb::RejectJoinPayload {
        user_id: "waiting".into(),
        reason: String::new(),
    };
    send(&f.s, &f.host, "reject_join", reject).await;
    assert_eq!(
        typed::<pb::JoinRejectedPayload>(&waiting, "join_rejected").code,
        "declined"
    );
    let kick = pb::KickUserPayload {
        user_id: "guest".into(),
        reason: String::new(),
    };
    send(&f.s, &f.host, "kick_user", kick).await;
    assert_eq!(
        typed::<pb::KickedPayload>(&f.guest, "kicked").code,
        "removed"
    );
    let tv = guest_only(&f.s, "tv").await;
    drain(&f.host);
    join(&f.s, &f.host, &tv, &f.room).await;
    raw(&f.s, &f.host, "leave_room", []).await;
    assert_eq!(drain(&f.host), Vec::<String>::new());
    let _: pb::UserLeftPayload = typed(&tv, "user_left");
    assert_eq!(typed::<pb::KickedPayload>(&tv, "kicked").code, "closed");
}

#[tokio::test]
async fn a_temporary_host_cannot_take_the_room_away() {
    let f = new_room().await;
    let third = member(&f.s, "third").await;
    join(&f.s, &f.host, &third, &f.room).await;
    settings(&f.s, &f.host, true, false).await;
    f.guest.rtt_ms.store(1, Ordering::Relaxed);
    f.s.remove_client(&f.host).await;
    drain(&f.guest);
    drain(&third);
    let at = away(&f.room, "host");
    f.s.sweep_rooms(at + 30_000).await;
    let p: pb::HostChangedPayload = typed(&f.guest, "host_changed");
    assert_eq!((p.new_host_id.as_str(), p.temporary), ("guest", true));

    send(
        &f.s,
        &f.guest,
        "transfer_host",
        pb::TransferHostPayload {
            new_host_id: "third".into(),
        },
    )
    .await;
    assert_eq!(refusal(&f.guest), "temporary_host");
    settings(&f.s, &f.guest, false, true).await;
    assert_eq!(refusal(&f.guest), "temporary_host");
    send(
        &f.s,
        &f.guest,
        "leave_room",
        pb::LeaveRoomPayload { end_for_all: true },
    )
    .await;
    assert_eq!(refusal(&f.guest), "temporary_host");
    let kick = |id: &str| pb::KickUserPayload {
        user_id: id.into(),
        reason: String::new(),
    };
    send(&f.s, &f.guest, "kick_user", kick("host")).await;
    assert_eq!(refusal(&f.guest), "temporary_host");
    // Everything else works: music, guests, newcomers.
    action(
        &f.s,
        &f.guest,
        pb::PlaybackActionPayload {
            action: "change_track".into(),
            track_info: Some(track("a")),
            ..Default::default()
        },
    )
    .await;
    assert_eq!(drain(&f.guest), ["sync_playback"]);
    let late = member(&f.s, "late").await;
    let state = join(&f.s, &f.guest, &late, &f.room).await.state.unwrap();
    assert_eq!(
        (state.host_id.as_str(), state.owner_id.as_str()),
        ("guest", "host")
    );

    // If the temporary host leaves too, the next one is temporary as well.
    drain(&third);
    raw(&f.s, &f.guest, "leave_room", []).await;
    let _: pb::UserLeftPayload = typed(&third, "user_left");
    assert!(typed::<pb::HostChangedPayload>(&third, "host_changed").temporary);
    let returning = member(&f.s, "temporary").await;
    reconnect(&f.s, &returning, &f.host_token).await;
    let p: pb::ReconnectedPayload = typed(&returning, "reconnected");
    let state = p.state.unwrap();
    assert!(p.is_host && state.owner_id.is_empty() && state.settings.unwrap().guests_control);
    drain(&third);
}

#[tokio::test]
async fn a_temporary_host_leads_for_good_once_the_owner_is_gone() {
    let f = new_room().await;
    f.s.remove_client(&f.host).await;
    let at = away(&f.room, "host");
    f.s.sweep_rooms(at + 30_000).await;
    f.s.sweep_rooms(at + 900_001).await;
    assert_eq!(
        drain(&f.guest),
        ["user_disconnected", "host_changed", "user_left"]
    );
    settings(&f.s, &f.guest, false, true).await;
    assert_eq!(drain(&f.guest), ["room_settings"]);
}

#[tokio::test]
async fn somebody_who_was_removed_is_marked_when_they_ask_again() {
    let s = server();
    let bad = "2001:db8:1:2::7".parse().unwrap();
    let host = member(&s, "host").await;
    create(&s, &host).await;
    let room = host.room().unwrap();
    let guest = client_from(&s, "guest", UaTier::Allow, bad);
    join(&s, &host, &guest, &room).await;
    let ask = async |c: &Arc<Client>| {
        ask_to_join(&s, c, &room).await;
        typed::<pb::JoinRequestPayload>(&host, "join_request").removed_before
    };
    send(
        &s,
        &host,
        "kick_user",
        pb::KickUserPayload {
            user_id: "guest".into(),
            reason: String::new(),
        },
    )
    .await;
    drain(&host);
    let again = client_from(&s, "again", UaTier::Allow, bad);
    assert!(ask(&again).await);
    let other = client_from(
        &s,
        "other",
        UaTier::Allow,
        "2001:db8:1:3::7".parse().unwrap(),
    );
    assert!(!ask(&other).await);
    // A host who comes later sees the mark too.
    let returning = member(&s, "temporary").await;
    let token = room.inner.read().members[0].token.clone();
    reconnect(&s, &returning, &token).await;
    let _: pb::ReconnectedPayload = typed(&returning, "reconnected");
    assert!(typed::<pb::JoinRequestPayload>(&returning, "join_request").removed_before);
    // Leaving by oneself leaves no mark.
    let calm = client_from(&s, "calm", UaTier::Allow, "198.51.100.9".parse().unwrap());
    drain(&returning);
    join(&s, &returning, &calm, &room).await;
    raw(&s, &calm, "leave_room", []).await;
    drain(&returning);
    ask_to_join(&s, &calm, &room).await;
    assert!(!typed::<pb::JoinRequestPayload>(&returning, "join_request").removed_before);
}

#[tokio::test]
async fn settings_and_who_added_a_song_survive_a_restart() {
    let f = new_room().await;
    settings(&f.s, &f.host, true, true).await;
    let song = pb::TrackInfo {
        isrc: "GBARL9300135".into(),
        explicit: 2,
        added_by: "guest".into(),
        suggested_by: "Guest".into(),
        ..track("a")
    };
    plays(&f, "a", vec![track("b"), song.clone()]).await;
    f.s.save_state().await.unwrap();
    let s = Server::new(f.s.config.clone(), f.s.store.clone(), UaPolicy::default());
    s.load_state().await.unwrap();
    let host = member(&s, "temporary").await;
    reconnect(&s, &host, &f.host_token).await;
    let state = typed::<pb::ReconnectedPayload>(&host, "reconnected")
        .state
        .unwrap();
    assert_eq!(
        state.settings.unwrap(),
        pb::RoomSettings {
            guests_control: true,
            open_door: true
        }
    );
    assert_eq!(
        state.queue[1],
        pb::TrackInfo {
            title: "a".into(),
            ..song
        }
    );
}

#[tokio::test]
async fn old_apps_are_told_to_update() {
    let config = Config::from_lookup(|name| (name == "MIN_PROTOCOL").then(|| "2".into())).unwrap();
    let s = Server::new(
        config,
        Arc::new(Store::open_in_memory().unwrap()),
        UaPolicy::default(),
    );
    let hello = |protocol| pb::ClientCapabilities {
        supports_protobuf: true,
        protocol,
        ..Default::default()
    };
    let old = client(&s, "old", UaTier::Allow);
    send(&s, &old, "client_capabilities", hello(1)).await;
    assert_eq!(refusal(&old), "client_too_old");
    assert!(old.is_closed());
    // Without a hello nobody gets in either.
    let silent = client(&s, "silent", UaTier::Allow);
    send(
        &s,
        &silent,
        "create_room",
        pb::CreateRoomPayload {
            username: "A".into(),
            ..Default::default()
        },
    )
    .await;
    assert_eq!(refusal(&silent), "client_too_old");
    assert!(silent.is_closed() && s.registry.read().rooms.is_empty());
    let new = client(&s, "new", UaTier::Allow);
    send(&s, &new, "client_capabilities", hello(2)).await;
    let _: pb::ServerCapabilities = typed(&new, "server_capabilities");
    create(&s, &new).await;
    assert!(Config::from_lookup(|name| (name == "MIN_PROTOCOL").then(|| "x".into())).is_err());
}
