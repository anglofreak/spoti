// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

//! The examples that the phone and the desktop test themselves against, seen from the server.

use metroserver::{
    state::{TrackRecord, state_hash},
    validation::{clean_name, sanitize_string, sanitize_track},
    wire::{self, CodecError, pb},
};
use prost::Message;
use serde_json::Value;

fn fixtures() -> Value {
    serde_json::from_str(include_str!("../fixtures/fixtures.json")).unwrap()
}
fn list<'a>(all: &'a Value, key: &str) -> &'a [Value] {
    let list = all[key].as_array().unwrap();
    assert!(!list.is_empty());
    list
}
fn unhex(value: &Value) -> Vec<u8> {
    let text = value.as_str().unwrap().as_bytes();
    assert_eq!(text.len() % 2, 0);
    text.chunks(2)
        .map(|pair| u8::from_str_radix(std::str::from_utf8(pair).unwrap(), 16).unwrap())
        .collect()
}
fn id(row: &Value) -> u64 {
    let id = &row["request_id"];
    id.as_u64()
        .unwrap_or_else(|| id.as_str().unwrap().parse().unwrap())
}

/// Decodes the payload as this message and encodes it again.
fn again(message: &str, payload: &[u8]) -> Option<Vec<u8>> {
    macro_rules! again {
        ($($name:ident),*) => {
            match message {
                $(stringify!($name) => pb::$name::decode(payload).ok()?.encode_to_vec(),)*
                other => panic!("the test does not know {other}"),
            }
        };
    }
    Some(again!(
        ClientCapabilities,
        ServerCapabilities,
        CreateRoomPayload,
        RoomCreatedPayload,
        JoinRoomPayload,
        JoinRequestPayload,
        ApproveJoinPayload,
        RejectJoinPayload,
        JoinApprovedPayload,
        JoinRejectedPayload,
        UserJoinedPayload,
        PlaybackActionPayload,
        BufferReadyPayload,
        BufferCompletePayload,
        BufferWaitPayload,
        PingPayload,
        PongPayload,
        SyncStatePayload,
        SuggestTrackPayload,
        SuggestionSubmittedPayload,
        SuggestionReceivedPayload,
        ApproveSuggestionPayload,
        RejectSuggestionPayload,
        SuggestionApprovedPayload,
        SuggestionRejectedPayload,
        RoomSettingsPayload,
        OfferSoundPayload,
        SoundOfferedPayload,
        SoundsPayload,
        PreviewRoomPayload,
        RoomPreviewPayload,
        GuestActionPayload,
        TransferHostPayload,
        HostChangedPayload,
        KickUserPayload,
        KickedPayload,
        UserLeftPayload,
        UserDisconnectedPayload,
        ReconnectPayload,
        ReconnectedPayload,
        UserReconnectedPayload,
        ServerRestartingPayload,
        LeaveRoomPayload,
        ErrorPayload
    ))
}

#[test]
fn every_message_is_read_and_written_byte_for_byte() {
    for row in list(&fixtures(), "messages") {
        let frame = unhex(&row["frame"]);
        let request = wire::decode_request(frame.clone().into()).unwrap();
        assert_eq!(
            (request.msg_type.as_str(), request.request_id),
            (row["type"].as_str().unwrap(), id(row))
        );
        let payload = match row["message"].as_str() {
            Some(message) => again(message, &request.payload).unwrap(),
            None => Vec::new(),
        };
        assert_eq!(payload, request.payload, "{}", row["name"]);
        let written = wire::encode_envelope(&request.msg_type, payload, request.request_id, false);
        assert_eq!(written, frame, "{}", row["name"]);
    }
}

#[test]
fn compressed_and_later_messages_are_read() {
    let all = fixtures();
    let ping = |row: &Value| {
        let request = wire::decode_request(unhex(&row["frame"]).into()).unwrap();
        assert_eq!(
            (request.msg_type.as_str(), request.request_id),
            (row["type"].as_str().unwrap(), id(row))
        );
        request
    };
    let p: pb::JoinRejectedPayload = ping(&all["compressed"][0]).decode_payload().unwrap();
    assert_eq!(
        p.reason,
        all["compressed"][0]["json"]["reason"].as_str().unwrap()
    );
    for row in list(&all, "compressed")[1..]
        .iter()
        .chain(list(&all, "later"))
    {
        let p: pb::PingPayload = ping(row).decode_payload().unwrap();
        assert_eq!(
            (p.client_time, p.sequence),
            (5000, row["json"]["sequence"].as_u64().unwrap()),
            "{}",
            row["name"]
        );
    }
}

#[test]
fn damaged_messages_are_refused() {
    for row in list(&fixtures(), "damaged") {
        let result = wire::decode_request(unhex(&row["frame"]).into());
        if row["part"] == "payload" {
            assert!(
                result
                    .unwrap()
                    .decode_payload::<pb::PingPayload>()
                    .is_none()
            );
        } else {
            assert_eq!(
                result.unwrap_err().0,
                CodecError::Invalid,
                "{}",
                row["name"]
            );
        }
    }
}

#[test]
fn texts_and_pictures_are_cleaned_as_the_examples_say() {
    let all = fixtures();
    for row in list(&all, "names") {
        let out = clean_name(row["in"].as_str().unwrap());
        assert_eq!(out, row["out"].as_str().unwrap(), "{}", row["in"]);
        assert_eq!(clean_name(&out), out);
    }
    for row in list(&all, "texts") {
        assert_eq!(
            sanitize_string(row["in"].as_str().unwrap(), 200),
            row["out"].as_str().unwrap()
        );
    }
    for row in list(&all, "pictures") {
        let address = row["address"].as_str().unwrap();
        let track = pb::TrackInfo {
            id: "a".into(),
            thumbnail: address.into(),
            ..Default::default()
        };
        let kept = sanitize_track(track).unwrap().thumbnail;
        assert_eq!(
            kept,
            if row["allowed"] == true { address } else { "" },
            "{address}"
        );
    }
}

#[test]
fn check_numbers_and_sizes_are_the_same_everywhere() {
    let all = fixtures();
    let record = |id: &Value| {
        TrackRecord::sanitized(pb::TrackInfo {
            id: id.as_str().unwrap().into(),
            ..Default::default()
        })
        .unwrap()
    };
    for row in list(&all, "state_hash") {
        let current = row["current"].is_string().then(|| record(&row["current"]));
        let queue = row["queue"]
            .as_array()
            .unwrap()
            .iter()
            .map(record)
            .collect::<Vec<_>>();
        assert_eq!(
            u64::from(state_hash(current.as_deref(), &queue)),
            row["hash"].as_u64().unwrap()
        );
    }
    for row in list(&all, "song_cost") {
        let song = &row["song"];
        let text = |key: &str| song[key].as_str().unwrap_or_default().to_owned();
        let track = pb::TrackInfo {
            id: text("id"),
            title: text("title"),
            artist: text("artist"),
            album: text("album"),
            thumbnail: text("thumbnail"),
            suggested_by: text("suggested_by"),
            isrc: text("isrc"),
            added_by: text("added_by"),
            ..Default::default()
        };
        let queue = [TrackRecord::sanitized(track).unwrap()];
        assert_eq!(
            metroserver::state::queue_bytes(&queue) as u64,
            row["cost"].as_u64().unwrap()
        );
    }
}
