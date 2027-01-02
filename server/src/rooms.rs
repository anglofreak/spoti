use crate::{
    client::{Client, broadcast},
    config::*,
    lifecycle::{assign_host, deliver_host, pick_deputy},
    playback::{PlaybackEvent, may_send_queue},
    server::{
        AppError, AppResult, Registry, RequestContext, Room, Server, current_room, decode, error,
        generate_id, generate_room_code, generate_token, host_ready, require_host,
        require_may_host, require_owner, required,
    },
    state::{Member, Notice, RoomInner, RoomState, Seat, Suggestion, TrackRecord, queue_bytes},
    validation::{allowed_picture, clean_name, sanitize_string, sanitize_track},
    wire::{self, DecodedRequest, pb},
};
use std::{sync::Arc, time::Instant};

fn room_not_found() -> AppError {
    error("room_not_found", "Room not found")
}
fn required_name(username: &str) -> AppResult<String> {
    required(username, "missing_username", "Username is required")?;
    let username = clean_name(username);
    required(&username, "invalid_username", "Username is invalid")?;
    Ok(username)
}
fn reason_or(reason: &str, default: &str) -> String {
    let reason = sanitize_string(reason, MAX_TRACK_TITLE_LENGTH);
    if reason.is_empty() {
        default.into()
    } else {
        reason
    }
}

impl Server {
    pub(crate) fn create_room(
        &self,
        client: &Arc<Client>,
        request: &DecodedRequest,
        context: &mut RequestContext,
    ) -> AppResult {
        require_may_host(client)?;
        let p: pb::CreateRoomPayload = decode(request, "Invalid create room payload")?;
        let username = required_name(&p.username)?;
        let picture = allowed_picture(p.picture);
        let mut registry = self.registry.write();
        client.require_unaffiliated(
            "Leave the current room before creating another",
            "Cancel the pending join request before creating a room",
        )?;
        let given_up = if registry.rooms.len() < MAX_ROOMS {
            None
        } else {
            let room = self.room_to_give_up(&registry);
            Some(room.ok_or_else(|| error("room_limit_reached", "Server is at room capacity"))?)
        };
        let made_here = |room: &Arc<Room>| room.inner.read().creator == Some(client.source);
        if registry.rooms.values().filter(|r| made_here(r)).count() >= MAX_ROOMS_PER_SOURCE {
            return Err(error(
                "too_many_rooms",
                "Too many rooms from this address at the same time",
            ));
        }
        registry
            .room_creates
            .count(client.source, Instant::now())
            .map_err(|wait| {
                error(
                    "rate_limited",
                    "Too many rooms created; try again in a minute",
                )
                .after(wait)
            })?;
        if let Some(room) = given_up {
            let mut inner = room.inner.write();
            self.close_room(
                &mut registry,
                &room,
                &mut inner,
                CODE_CLOSED,
                ROOM_UNAVAILABLE_REASON,
            );
        }
        let mut room_code = generate_room_code();
        while registry.rooms.contains_key(&room_code) {
            room_code = generate_room_code();
        }
        let user_id = client.fresh_id();
        let session_token = generate_token();
        let room = Room::new(
            room_code.clone(),
            RoomInner {
                members: vec![Member {
                    picture,
                    ..Member::new(
                        user_id.clone(),
                        username.clone(),
                        session_token.clone(),
                        Seat::Online(client.clone()),
                    )
                }],
                host_id: user_id.clone(),
                creator: Some(client.source),
                active_at: self.now_ms(),
                state: RoomState {
                    last_update: self.now_ms(),
                    volume: 1.0,
                    ..Default::default()
                },
                ..Default::default()
            },
        );
        client.set_member(&room, &user_id, &username);
        registry.tokens.insert(session_token.clone(), room.clone());
        self.mark_dirty(&room);
        registry.rooms.insert(room_code.clone(), room);
        drop(registry);
        context.reply(
            client,
            MSG_TYPE_ROOM_CREATED,
            &pb::RoomCreatedPayload {
                room_code,
                user_id,
                session_token,
            },
        );
        Ok(())
    }

    /// The room that an invitation leads to.
    fn room_of_code(&self, client: &Client, code: &str) -> AppResult<Arc<Room>> {
        required(code, "missing_room_code", "Room code is required")?;
        let code = sanitize_string(code, MAX_ROOM_CODE_LENGTH).to_ascii_uppercase();
        required(&code, "invalid_room_code", "Room code is invalid")?;
        let now = Instant::now();
        let mut registry = self.registry.write();
        // Right codes are refused too, otherwise the answer would still tell them apart.
        if let Some(wait) = registry.wrong_codes.wait(client.source, now) {
            return Err(error("too_many_codes", "Too many wrong codes").after(wait));
        }
        let Some(room) = registry.rooms.get(&code).cloned() else {
            let _ = registry.wrong_codes.count(client.source, now);
            return Err(room_not_found());
        };
        Ok(room)
    }

    /// Whose room it is and how many are in it. Whoever has the code could go in and see that too.
    pub(crate) fn preview_room(
        &self,
        client: &Arc<Client>,
        request: &DecodedRequest,
        context: &mut RequestContext,
    ) -> AppResult {
        let p: pb::PreviewRoomPayload = decode(request, "Invalid preview room payload")?;
        let room = self.room_of_code(client, &p.room_code)?;
        let inner = room.inner.read();
        let owner = match inner.owner_id.as_str() {
            "" => &inner.host_id,
            owner => owner,
        };
        let Some(host) = inner.member(owner) else {
            return Err(error("room_invalid", "Room is no longer valid"));
        };
        let preview = pb::RoomPreviewPayload {
            room_code: room.code.clone(),
            host_name: host.username.clone(),
            host_picture: host.picture.clone(),
            people: inner.members.len() as i32,
        };
        drop(inner);
        context.reply(client, MSG_TYPE_ROOM_PREVIEW, &preview);
        Ok(())
    }

    pub(crate) async fn join_room(
        &self,
        client: &Arc<Client>,
        request: &DecodedRequest,
    ) -> AppResult {
        let p: pb::JoinRoomPayload = decode(request, "Invalid join room payload")?;
        let username = required_name(&p.username)?;
        client.require_unaffiliated(
            "Leave the current room before joining another",
            "You already have a pending join request",
        )?;
        let room = self.room_of_code(client, &p.room_code)?;
        let _gate = room.sync_gate.lock().await;
        // Before the room, as everywhere: in the other order this and a save could wait for each
        // other for ever.
        let mut registry = self.registry.write();
        if !registry.registered(&room) {
            return Err(room_not_found());
        }
        let mut inner = room.inner.write();
        if inner.members.len() >= MAX_CLIENTS_PER_ROOM {
            return Err(error("room_full", "Room is full"));
        }
        if inner.pending_joins.len() >= MAX_PENDING_JOINS {
            return Err(
                error("too_many_pending", "Too many pending join requests").after(PENDING_RETRY)
            );
        }
        if inner.host_id.is_empty() {
            return Err(error("room_invalid", "Room is no longer valid"));
        }
        if let Some(host) = inner.host() {
            host_ready(host)?;
        }
        registry
            .join_requests
            .count(client.source, Instant::now())
            .map_err(|wait| error("rate_limited", "Too many join requests").after(wait))?;
        let user_id = client.fresh_id();
        client.set_pending(&room, username, allowed_picture(p.picture));
        inner.pending_joins.insert(user_id.clone(), client.clone());
        // An absent host gets the request when it returns or is replaced.
        if let Some(host) = inner.host() {
            send_join_request(host, &inner, &user_id, client);
        }
        Ok(())
    }

    pub(crate) async fn approve_join(
        &self,
        client: &Arc<Client>,
        request: &DecodedRequest,
    ) -> AppResult {
        let p: pb::ApproveJoinPayload = decode(request, "Invalid approve join payload")?;
        required(&p.user_id, "missing_user_id", "User ID is required")?;
        let room = current_room(client)?;
        let _gate = room.sync_gate.lock().await;
        let session_token = generate_token();
        let (joining, snapshot) = {
            let mut registry = self.registry.write();
            let mut inner = room.inner.write();
            require_host(&inner, client, "Only the host can approve join requests")?;
            let joining = inner
                .pending_joins
                .get(&p.user_id)
                .cloned()
                .ok_or_else(|| error("join_request_not_found", "Join request not found"))?;
            if joining.is_closed() {
                inner.pending_joins.remove(&p.user_id);
                joining.clear_affiliation();
                return Err(error("user_disconnected", "User has disconnected"));
            }
            if inner.members.len() >= MAX_CLIENTS_PER_ROOM {
                return Err(error("room_full", "Room is full"));
            }
            inner.pending_joins.remove(&p.user_id);
            let username = joining.username();
            let picture = joining.picture();
            joining.set_member(&room, &p.user_id, &username);
            broadcast(
                inner.online(),
                MSG_TYPE_USER_JOINED,
                &pb::UserJoinedPayload {
                    user_id: p.user_id.clone(),
                    username: username.clone(),
                    picture: picture.clone(),
                },
            );
            inner.members.push(Member {
                picture,
                ..Member::new(
                    p.user_id.clone(),
                    username,
                    session_token.clone(),
                    Seat::Online(joining.clone()),
                )
            });
            inner.active_at = self.now_ms();
            inner.had_company |= inner
                .creator
                .is_none_or(|creator| neighbourhood(creator) != neighbourhood(joining.source));
            registry.tokens.insert(session_token.clone(), room.clone());
            self.mark_dirty(&room);
            (joining, inner.snapshot(self.now_ms()))
        };
        joining.send_payload(
            MSG_TYPE_JOIN_APPROVED,
            wire::encode_join_approved(
                &pb::JoinApprovedPayload {
                    room_code: room.code.clone(),
                    user_id: p.user_id,
                    session_token,
                    state: None,
                },
                &snapshot.encode(&room.code),
            ),
            0,
        );
        Ok(())
    }

    pub(crate) async fn reject_join(
        &self,
        client: &Arc<Client>,
        request: &DecodedRequest,
    ) -> AppResult {
        let p: pb::RejectJoinPayload = decode(request, "Invalid reject join payload")?;
        required(&p.user_id, "missing_user_id", "User ID is required")?;
        let room = current_room(client)?;
        let _gate = room.sync_gate.lock().await;
        let mut inner = room.inner.write();
        require_host(&inner, client, "Only the host can reject join requests")?;
        let joining = inner
            .pending_joins
            .remove(&p.user_id)
            .ok_or_else(|| error("join_request_not_found", "Join request not found"))?;
        let reason = reason_or(&p.reason, DEFAULT_JOIN_REJECTION);
        reject_applicant(&joining, CODE_DECLINED, &reason);
        Ok(())
    }

    pub(crate) async fn transfer_host(
        &self,
        client: &Arc<Client>,
        request: &DecodedRequest,
    ) -> AppResult {
        let p: pb::TransferHostPayload = decode(request, "Invalid transfer host payload")?;
        required(
            &p.new_host_id,
            "missing_user_id",
            "New host user ID is required",
        )?;
        let room = current_room(client)?;
        let _gate = room.sync_gate.lock().await;
        let mut inner = room.inner.write();
        require_host(&inner, client, "Only the host can transfer ownership")?;
        require_owner(&inner)?;
        if p.new_host_id == inner.host_id {
            return Err(error("cannot_transfer_to_self", "You are already the host"));
        }
        let target = inner
            .member(&p.new_host_id)
            .and_then(Member::client)
            .filter(|target| !target.is_closed())
            .ok_or_else(|| error("user_not_found", "Target user not found in room"))?;
        if !target.can_host() {
            return Err(error(
                "host_not_allowed",
                "That user's client is not allowed to host rooms",
            ));
        }
        inner.owner_id.clear();
        let changed = assign_host(&mut inner, p.new_host_id);
        deliver_host(&inner, changed, None);
        self.mark_dirty(&room);
        Ok(())
    }

    pub(crate) async fn kick_user(
        &self,
        client: &Arc<Client>,
        request: &DecodedRequest,
    ) -> AppResult {
        let p: pb::KickUserPayload = decode(request, "Invalid kick user payload")?;
        required(&p.user_id, "missing_user_id", "User ID is required")?;
        let room = current_room(client)?;
        let _gate = room.sync_gate.lock().await;
        let mut registry = self.registry.write();
        let mut inner = room.inner.write();
        require_host(&inner, client, "Only the host can kick users")?;
        if p.user_id == inner.host_id {
            return Err(error("cannot_kick_self", "You cannot kick yourself"));
        }
        if p.user_id == inner.owner_id {
            require_owner(&inner)?;
        }
        let member = registry
            .remove_member(&mut inner, &p.user_id)
            .ok_or_else(|| error("user_not_found", "User not found in room"))?;
        if let Some(source) = member.source {
            inner.remember_removed(source);
        }
        self.mark_dirty(&room);
        if let Some(target) = member.client() {
            target.send(
                MSG_TYPE_KICKED,
                &pb::KickedPayload {
                    reason: reason_or(&p.reason, DEFAULT_KICK_REASON),
                    code: CODE_REMOVED.into(),
                },
                0,
            );
            target.clear_affiliation();
        }
        announce_departure(&inner, member);
        Ok(())
    }

    pub(crate) async fn leave_room(
        &self,
        client: &Arc<Client>,
        request: &DecodedRequest,
    ) -> AppResult {
        let p: pb::LeaveRoomPayload = decode(request, "Invalid leave room payload")?;
        self.cancel_join(client).await;
        let Some(room) = client.room() else {
            // A host may still act on the withdrawn request, so the next one gets a new ID.
            client.set_id(generate_id("user"));
            return Ok(());
        };
        let _gate = room.sync_gate.lock().await;
        let mut registry = self.registry.write();
        let mut inner = room.inner.write();
        if p.end_for_all {
            require_host(&inner, client, "Only the host can end the room")?;
            require_owner(&inner)?;
            self.close_room(
                &mut registry,
                &room,
                &mut inner,
                CODE_ENDED,
                ROOM_ENDED_REASON,
            );
            return Ok(());
        }
        client.clear_affiliation();
        if let Some(id) = inner.seat_of(client).map(|member| member.id.clone()) {
            self.remove_and_announce(&mut registry, &room, &mut inner, &id);
        }
        Ok(())
    }

    /// Withdraws a pending join request, if the host has not decided it yet.
    pub(crate) async fn cancel_join(&self, client: &Arc<Client>) {
        let Some(room) = client.pending_room() else {
            return;
        };
        let _gate = room.sync_gate.lock().await;
        let mut inner = room.inner.write();
        if inner.pending_joins.remove(&client.id()).is_some() {
            client.clear_affiliation();
        }
    }

    pub(crate) async fn suggest_track(
        &self,
        client: &Arc<Client>,
        request: &DecodedRequest,
        context: &mut RequestContext,
    ) -> AppResult {
        let p: pb::SuggestTrackPayload = decode(request, "Invalid suggest track payload")?;
        let room = current_room(client)?;
        let track = p
            .track_info
            .ok_or_else(|| error("missing_track_info", "Track info is required"))?;
        let track = sanitize_track(track)
            .ok_or_else(|| error("invalid_track_info", "Track must have ID and title"))?;
        let _gate = room.sync_gate.lock().await;
        let mut inner = room.inner.write();
        let member = inner
            .seat_of(client)
            .ok_or_else(|| error("not_in_room", "You are not in a room"))?;
        if member.id == inner.host_id {
            return Ok(());
        }
        let acknowledged = client.has_feature(FEATURE_SUGGESTION_ACK);
        let mine = || {
            inner
                .suggestions
                .iter()
                .filter(|s| s.from_user_id == member.id)
        };
        let suggestion = if let Some(existing) = mine().find(|s| s.track.id == track.id) {
            if !acknowledged {
                return Err(error(
                    "duplicate_suggestion",
                    "You already suggested this track",
                ));
            }
            existing.clone()
        } else {
            if inner.suggestions.len() >= MAX_PENDING_SUGGESTIONS {
                return Err(error("suggestions_full", "Too many pending suggestions"));
            }
            if mine().count() >= MAX_SUGGESTIONS_PER_USER {
                return Err(error(
                    "too_many_suggestions",
                    "You have too many pending suggestions",
                ));
            }
            if let Some(host) = inner.host() {
                host_ready(host)?;
            }
            client.count_suggestion()?;
            let suggestion = Suggestion {
                id: generate_id("sug"),
                from_user_id: member.id.clone(),
                from_username: member.username.clone(),
                // Who adds a song is not for the guest to say.
                track: pb::TrackInfo {
                    suggested_by: member.username.clone(),
                    added_by: member.id.clone(),
                    ..track
                },
            };
            inner.suggestions.push(suggestion.clone());
            inner.active_at = self.now_ms();
            self.mark_dirty(&room);
            if let Some(host) = inner.host() {
                send_suggestion(host, &suggestion);
            }
            suggestion
        };
        if acknowledged {
            context.reply(
                client,
                MSG_TYPE_SUGGESTION_SUBMITTED,
                &pb::SuggestionSubmittedPayload {
                    suggestion_id: suggestion.id,
                    track_info: Some(suggestion.track),
                },
            );
        }
        Ok(())
    }

    pub(crate) async fn approve_suggestion(
        &self,
        client: &Arc<Client>,
        request: &DecodedRequest,
    ) -> AppResult {
        let p: pb::ApproveSuggestionPayload =
            decode(request, "Invalid approve suggestion payload")?;
        required(
            &p.suggestion_id,
            "missing_suggestion_id",
            "Suggestion ID is required",
        )?;
        let room = current_room(client)?;
        let _gate = room.sync_gate.lock().await;
        let (author, notice, event, clients) = {
            let mut inner = room.inner.write();
            require_host(&inner, client, "Only the host can approve suggestions")?;
            let index = suggestion_index(&inner, &p.suggestion_id)?;
            let suggestion = inner.suggestions[index].clone();
            let info = pb::TrackInfo {
                suggested_by: suggestion.from_username.clone(),
                added_by: suggestion.from_user_id.clone(),
                ..suggestion.track.clone()
            };
            let track = TrackRecord::new(info.clone());
            if !p.placed {
                may_send_queue(&mut inner)?;
                inner.state.enqueue(track.clone(), true)?;
                inner.state.revision += 1;
                let bytes = queue_bytes(&inner.state.queue);
                inner.sent_queues.add(bytes);
            }
            let suggestion = inner.suggestions.remove(index);
            self.mark_dirty(&room);
            // A host who has placed the song has already sent the queue.
            let event = (!p.placed).then(|| PlaybackEvent {
                message: pb::PlaybackActionPayload {
                    action: ACTION_QUEUE_ADD.into(),
                    insert_next: true,
                    server_time: self.now_ms(),
                    revision: inner.state.revision,
                    ..Default::default()
                },
                track: Some(track),
                queue: inner.state.queue.clone(),
            });
            let notice = Notice::Approved {
                suggestion_id: suggestion.id,
                track: info,
            };
            let clients = inner.online().cloned().collect::<Vec<_>>();
            (suggestion.from_user_id, notice, event, clients)
        };
        if let Some(event) = event {
            event.broadcast(&clients);
        }
        self.deliver_notice(&room, &author, notice);
        Ok(())
    }

    pub(crate) async fn reject_suggestion(
        &self,
        client: &Arc<Client>,
        request: &DecodedRequest,
    ) -> AppResult {
        let p: pb::RejectSuggestionPayload = decode(request, "Invalid reject suggestion payload")?;
        required(
            &p.suggestion_id,
            "missing_suggestion_id",
            "Suggestion ID is required",
        )?;
        let room = current_room(client)?;
        let _gate = room.sync_gate.lock().await;
        let suggestion = {
            let mut inner = room.inner.write();
            require_host(&inner, client, "Only the host can reject suggestions")?;
            let index = suggestion_index(&inner, &p.suggestion_id)?;
            self.mark_dirty(&room);
            inner.suggestions.remove(index)
        };
        self.deliver_notice(
            &room,
            &suggestion.from_user_id,
            Notice::Rejected {
                suggestion_id: suggestion.id,
                reason: sanitize_string(&p.reason, MAX_TRACK_TITLE_LENGTH),
            },
        );
        Ok(())
    }

    /// Keeps the outcome for a member who is away, or whose connection just overflowed.
    fn deliver_notice(&self, room: &Room, author: &str, notice: Notice) {
        let mut inner = room.inner.write();
        let Some(member) = inner.member_mut(author) else {
            return;
        };
        if member.client().is_some_and(|c| send_notice(c, &notice)) {
            return;
        }
        if member.notices.len() < MAX_SUGGESTIONS_PER_USER {
            member.notices.push(notice);
            self.mark_dirty(room);
        }
    }

    /// Removes a member for good, tells the others, and replaces the host if it was the one.
    pub(crate) fn remove_and_announce(
        &self,
        registry: &mut Registry,
        room: &Arc<Room>,
        inner: &mut RoomInner,
        id: &str,
    ) {
        let Some(member) = registry.remove_member(inner, id) else {
            return;
        };
        self.mark_dirty(room);
        announce_departure(inner, member);
        if inner.host_id == id {
            let deputy = pick_deputy(inner).unwrap_or_default();
            let changed = assign_host(inner, deputy);
            deliver_host(inner, changed, None);
        }
        self.close_if_abandoned(registry, room, inner);
    }

    /// Ends a room without members, or one whose members can never host it.
    pub(crate) fn close_if_abandoned(
        &self,
        registry: &mut Registry,
        room: &Arc<Room>,
        inner: &mut RoomInner,
    ) {
        let reason = if inner.members.is_empty() {
            ROOM_UNAVAILABLE_REASON
        } else if inner.host_id.is_empty() && inner.members.iter().all(|m| m.client().is_some()) {
            ROOM_CLOSED_REASON
        } else {
            return;
        };
        self.close_room(registry, room, inner, CODE_CLOSED, reason);
    }

    /// Ends a room for everyone in it and everyone who waits for it.
    pub(crate) fn close_room(
        &self,
        registry: &mut Registry,
        room: &Arc<Room>,
        inner: &mut RoomInner,
        code: &str,
        reason: &str,
    ) {
        registry.rooms.remove(&room.code);
        self.mark_dirty(room);
        inner.sounds.clear();
        let kicked = pb::KickedPayload {
            reason: reason.into(),
            code: code.into(),
        };
        for member in inner.members.drain(..) {
            registry.tokens.remove(&member.token);
            if let Some(client) = member.client() {
                client.send(MSG_TYPE_KICKED, &kicked, 0);
                client.clear_affiliation();
            }
        }
        for applicant in std::mem::take(&mut inner.pending_joins).into_values() {
            reject_applicant(&applicant, code, reason);
        }
    }
}

impl Registry {
    fn remove_member(&mut self, inner: &mut RoomInner, id: &str) -> Option<Member> {
        let index = inner.members.iter().position(|member| member.id == id)?;
        let member = inner.members.remove(index);
        self.tokens.remove(&member.token);
        inner.suggestions.retain(|s| s.from_user_id != id);
        if inner.owner_id == id {
            inner.owner_id.clear();
        }
        Some(member)
    }
}

fn announce_departure(inner: &RoomInner, member: Member) {
    broadcast(
        inner.online(),
        MSG_TYPE_USER_LEFT,
        &pb::UserLeftPayload {
            user_id: member.id,
            username: member.username,
        },
    );
}
fn reject_applicant(applicant: &Client, code: &str, reason: &str) {
    applicant.send(
        MSG_TYPE_JOIN_REJECTED,
        &pb::JoinRejectedPayload {
            reason: reason.into(),
            code: code.into(),
        },
        0,
    );
    applicant.clear_affiliation();
}
fn suggestion_index(inner: &RoomInner, id: &str) -> AppResult<usize> {
    inner
        .suggestions
        .iter()
        .position(|suggestion| suggestion.id == id)
        .ok_or_else(|| error("suggestion_not_found", "Suggestion not found"))
}
pub(crate) fn send_join_request(
    host: &Client,
    inner: &RoomInner,
    user_id: &str,
    applicant: &Client,
) {
    host.send(
        MSG_TYPE_JOIN_REQUEST,
        &pb::JoinRequestPayload {
            user_id: user_id.into(),
            username: applicant.username(),
            removed_before: inner.removed.contains(&applicant.source),
            picture: applicant.picture(),
        },
        0,
    );
}
pub(crate) fn send_suggestion(host: &Client, suggestion: &Suggestion) {
    host.send(
        MSG_TYPE_SUGGESTION_RECEIVED,
        &pb::SuggestionReceivedPayload {
            suggestion_id: suggestion.id.clone(),
            from_user_id: suggestion.from_user_id.clone(),
            from_username: suggestion.from_username.clone(),
            track_info: Some(suggestion.track.clone()),
        },
        0,
    );
}
pub(crate) fn send_notice(client: &Client, notice: &Notice) -> bool {
    match notice.clone() {
        Notice::Approved {
            suggestion_id,
            track,
        } => client.send(
            MSG_TYPE_SUGGESTION_APPROVED,
            &pb::SuggestionApprovedPayload {
                suggestion_id,
                track_info: Some(track),
            },
            0,
        ),
        Notice::Rejected {
            suggestion_id,
            reason,
        } => client.send(
            MSG_TYPE_SUGGESTION_REJECTED,
            &pb::SuggestionRejectedPayload {
                suggestion_id,
                reason,
            },
            0,
        ),
    }
}
