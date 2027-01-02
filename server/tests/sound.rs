// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

//! The file that the host plays, on its way to the guests.

mod common;

use common::*;
use metroserver::{client::Client, config::*, policy::UaTier, server::Server, wire::pb};
use std::{net::SocketAddr, sync::Arc, time::Duration};
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::{TcpListener, TcpStream},
    time::timeout,
};

const PAGE: &str = "https://xpui.app.spotify.com";

async fn listening() -> (Arc<Server>, SocketAddr) {
    let s = server();
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let address = listener.local_addr().unwrap();
    tokio::spawn(s.clone().serve(listener));
    (s, address)
}
/// Sends one request and returns the status, the header in lower case, and the body.
async fn ask(at: SocketAddr, line: &str, origin: &str, body: &[u8]) -> (u16, String, Vec<u8>) {
    let mut stream = TcpStream::connect(at).await.unwrap();
    let origin = match origin {
        "" => String::new(),
        origin => format!("Origin: {origin}\r\n"),
    };
    let head = format!(
        "{line} HTTP/1.1\r\nHost: sound.test\r\n{origin}Connection: close\r\nContent-Length: {}\r\n\r\n",
        body.len()
    );
    stream.write_all(head.as_bytes()).await.unwrap();
    // The server may refuse without reading.
    let _ = stream.write_all(body).await;
    let mut answer = Vec::new();
    let _ = stream.read_to_end(&mut answer).await;
    let end = answer.windows(4).position(|w| w == b"\r\n\r\n").unwrap();
    let head = String::from_utf8(answer[..end].to_vec()).unwrap();
    let status = head[9..12].parse().unwrap();
    (status, head.to_lowercase(), answer[end + 4..].to_vec())
}
/// A host and a guest who both know the feature.
async fn pair(s: &Server) -> (Arc<Client>, Arc<Client>) {
    let (host, guest) = (
        client(s, "host", UaTier::Allow),
        client(s, "guest", UaTier::Allow),
    );
    for c in [&host, &guest] {
        let capabilities = negotiate(s, c, &[FEATURE_SOUND]).await;
        assert_eq!(capabilities.features, [FEATURE_SOUND]);
    }
    create(s, &host).await;
    join(s, &host, &guest, &host.room().unwrap()).await;
    drain(&host);
    drain(&guest);
    (host, guest)
}
async fn offer(s: &Server, host: &Arc<Client>, id: &str, size: usize) {
    let p = pb::OfferSoundPayload {
        track_id: id.into(),
        size: size as i64,
        mime: "audio/mpeg".into(),
    };
    send(s, host, MSG_TYPE_OFFER_SOUND, p).await;
}
async fn shared(s: &Server, host: &Arc<Client>, id: &str, size: usize) -> pb::SoundOfferedPayload {
    offer(s, host, id, size).await;
    let _: pb::SoundsPayload = typed(host, MSG_TYPE_SOUNDS);
    typed(host, MSG_TYPE_SOUND_OFFERED)
}

#[tokio::test]
async fn a_guest_gets_every_piece_as_the_host_has_it() {
    let (s, at) = listening().await;
    let (host, guest) = pair(&s).await;
    let file = (0..SOUND_PIECE_BYTES + 1000)
        .map(|i| (i % 251) as u8)
        .collect::<Vec<_>>();
    let mine = shared(&s, &host, "a", file.len()).await;
    let told: pb::SoundsPayload = typed(&guest, MSG_TYPE_SOUNDS);
    let sound = &told.sounds[0];
    assert_eq!(sound.sound_id, mine.sound_id);
    assert_eq!(
        (sound.size, sound.mime.as_str()),
        (file.len() as i64, "audio/mpeg")
    );
    let (id, key) = (&mine.sound_id, &mine.key);

    // The guest asks before the host has sent anything, and the page of the desktop client may.
    let waits = tokio::spawn({
        let line = format!("GET /sound/{id}/1");
        async move { ask(at, &line, PAGE, b"").await }
    });
    tokio::time::sleep(Duration::from_millis(100)).await;
    assert!(!waits.is_finished());
    for (index, piece) in file.chunks(SOUND_PIECE_BYTES).enumerate().rev() {
        let line = format!("POST /sound/{id}/{index}/{key}");
        let (status, head, _) = ask(at, &line, PAGE, piece).await;
        assert_eq!(status, 200);
        assert!(head.contains(&format!("access-control-allow-origin: {PAGE}")));
    }
    let (status, head, last) = timeout(Duration::from_secs(2), waits)
        .await
        .unwrap()
        .unwrap();
    assert_eq!((status, last.as_slice()), (200, &file[SOUND_PIECE_BYTES..]));
    assert!(head.contains("cache-control: no-store"));
    let (_, _, first) = ask(at, &format!("GET /sound/{id}/0"), "", b"").await;
    assert_eq!(first, file[..SOUND_PIECE_BYTES]);
}

#[tokio::test]
async fn strangers_get_nothing_and_add_nothing() {
    let (s, at) = listening().await;
    let (host, _) = pair(&s).await;
    let mine = shared(&s, &host, "a", 10).await;
    let (id, key) = (&mine.sound_id, &mine.key);
    for (line, origin, status) in [
        (format!("GET /sound/{}/0", "0".repeat(64)), "", 404),
        (format!("GET /sound/{id}/1"), "", 404),
        (format!("GET /sound/{id}/x"), "", 404),
        (format!("GET /sound/{id}"), "", 404),
        (format!("GET /sound/{id}/0"), "https://example.test", 403),
        (format!("POST /sound/{id}/0/wrong"), "", 404),
        (format!("POST /sound/{id}/1/{key}"), "", 404),
        // Shorter and longer than it was said to be.
        (format!("POST /sound/{id}/0/{key}"), "", 400),
        (format!("PUT /sound/{id}/0/{key}"), "", 404),
    ] {
        assert_eq!(ask(at, &line, origin, b"short").await.0, status, "{line}");
    }
    let line = format!("POST /sound/{id}/0/{key}");
    assert_eq!(ask(at, &line, "", b"much too long").await.0, 400);
}

#[tokio::test]
async fn only_the_host_shares_and_a_refused_song_is_told() {
    let s = server();
    let (host, guest) = pair(&s).await;
    offer(&s, &guest, "a", 10).await;
    error(&guest, "not_host", "Only the host can share sound");
    let none = shared(&s, &host, "a", 0).await;
    assert!(none.sound_id.is_empty() && none.key.is_empty());
    let told: pb::SoundsPayload = typed(&guest, MSG_TYPE_SOUNDS);
    assert_eq!(
        (
            told.sounds[0].track_id.as_str(),
            told.sounds[0].sound_id.as_str()
        ),
        ("a", "")
    );
    offer(&s, &host, "b", MAX_SOUND_BYTES + 1).await;
    let told: pb::SoundsPayload = typed(&host, MSG_TYPE_SOUNDS);
    assert_eq!(told.sounds.len(), 2);
    assert!(told.sounds[1].sound_id.is_empty());
    error(&host, "sound_refused", "This file cannot be shared");
}

#[tokio::test]
async fn old_sounds_go_and_give_their_memory_back() {
    let (s, at) = listening().await;
    let (host, _) = pair(&s).await;
    let first = shared(&s, &host, "0", MAX_SOUND_BYTES).await;
    let waits = tokio::spawn({
        let line = format!("GET /sound/{}/0", first.sound_id);
        async move { ask(at, &line, "", b"").await.0 }
    });
    // Each of these would fill the memory if the ones before stayed.
    for i in 1..20 {
        let offered = shared(&s, &host, &i.to_string(), MAX_SOUND_BYTES / 2).await;
        assert!(!offered.sound_id.is_empty(), "{i}");
    }
    // Whoever still waits for a song that is gone is told so.
    assert_eq!(
        timeout(Duration::from_secs(5), waits)
            .await
            .unwrap()
            .unwrap(),
        404
    );
    send(
        &s,
        &host,
        MSG_TYPE_LEAVE_ROOM,
        pb::LeaveRoomPayload { end_for_all: true },
    )
    .await;
    let other = client(&s, "other", UaTier::Allow);
    negotiate(&s, &other, &[FEATURE_SOUND]).await;
    create(&s, &other).await;
    for i in 0..2 {
        assert!(
            !shared(&s, &other, &i.to_string(), MAX_SOUND_BYTES)
                .await
                .sound_id
                .is_empty()
        );
    }
    // One home cannot take more than half of it.
    offer(&s, &other, "2", MAX_SOUND_BYTES).await;
    let told: pb::SoundsPayload = typed(&other, MSG_TYPE_SOUNDS);
    assert!(told.sounds[2].sound_id.is_empty());
    error(
        &other,
        "sound_busy",
        "Too much sound is shared at the moment",
    );
}

#[tokio::test]
async fn whoever_joins_later_sees_the_pictures_and_the_sound() {
    let s = server();
    let picture = format!("https://i.scdn.co/image/{}", "ab".repeat(20));
    let host = client(&s, "host", UaTier::Allow);
    let p = pb::CreateRoomPayload {
        username: "Alice".into(),
        picture: picture.clone(),
    };
    send(&s, &host, MSG_TYPE_CREATE_ROOM, p).await;
    let room: pb::RoomCreatedPayload = typed(&host, MSG_TYPE_ROOM_CREATED);
    offer(&s, &host, "a", 10).await;
    drain(&host);
    let guest = client(&s, "guest", UaTier::Allow);
    let p = pb::JoinRoomPayload {
        room_code: room.room_code,
        username: "Bob".into(),
        // Anything else would tell its owner who is in the room.
        picture: "https://example.test/me.jpg".into(),
    };
    send(&s, &guest, MSG_TYPE_JOIN_ROOM, p).await;
    let asks: pb::JoinRequestPayload = typed(&host, MSG_TYPE_JOIN_REQUEST);
    assert_eq!(asks.picture, "");
    let p = pb::ApproveJoinPayload {
        user_id: asks.user_id,
    };
    send(&s, &host, MSG_TYPE_APPROVE_JOIN, p).await;
    let state = typed::<pb::JoinApprovedPayload>(&guest, MSG_TYPE_JOIN_APPROVED)
        .state
        .unwrap();
    let pictures = state.users.iter().map(|user| user.picture.as_str());
    assert_eq!(pictures.collect::<Vec<_>>(), [picture.as_str(), ""]);
    assert_eq!(state.sounds[0].size, 10);
}
