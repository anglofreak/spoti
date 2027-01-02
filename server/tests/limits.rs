// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

//! What a stranger with the address and the source code can try, over real connections where the
//! network matters. Each test says what happens instead.

mod common;

use bytes::Bytes;
use common::*;
use flate2::{Compression, write::GzEncoder};
use futures_util::{SinkExt, StreamExt};
use metroserver::{
    client::Client,
    config::{Config, request_source},
    policy::{UaPolicy, UaTier},
    server::Server,
    store::Store,
    wire::{self, pb},
};
use prost::Message;
use std::{io::Write, net::IpAddr, sync::Arc, time::Duration};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio_tungstenite::tungstenite::{
    Message as Frame,
    protocol::frame::{
        Frame as Part,
        coding::{Data, OpCode},
    },
};

fn refusal(c: &Client) -> pb::ErrorPayload {
    typed(c, "error")
}
async fn try_code(s: &Server, c: &Arc<Client>, room_code: &str) -> pb::ErrorPayload {
    let p = pb::JoinRoomPayload {
        room_code: room_code.into(),
        username: "x".into(),
        ..Default::default()
    };
    send(s, c, "join_room", p).await;
    refusal(c)
}
fn address(n: usize) -> IpAddr {
    IpAddr::from([10, (n >> 16) as u8, (n >> 8) as u8, n as u8])
}
async fn until(what: impl Fn() -> bool) {
    within(async {
        while !what() {
            tokio::time::sleep(Duration::from_millis(5)).await;
        }
    })
    .await;
}

#[tokio::test]
async fn an_address_gets_ten_wrong_codes_and_then_no_answer_even_to_right_ones() {
    let f = room_fixture().await;
    let source = "2001:db8:1:2::1".parse().unwrap();
    for i in 0..10 {
        // Another connection does not help.
        let c = client_from(&f.s, "guesser", UaTier::Allow, source);
        assert_eq!(
            try_code(&f.s, &c, &format!("AAAAAA{i:02}")).await.code,
            "room_not_found"
        );
    }
    let c = client_from(&f.s, "guesser", UaTier::Allow, source);
    for code in ["AAAAAAAA", &f.room.code] {
        let p = try_code(&f.s, &c, code).await;
        assert_eq!(p.code, "too_many_codes");
        assert!(
            (590_000..=600_000).contains(&p.retry_after_ms),
            "{}",
            p.retry_after_ms
        );
    }
    assert!(f.host.take_message().is_none());
    // Everybody else still gets in.
    let honest = client_from(
        &f.s,
        "honest",
        UaTier::Allow,
        "198.51.100.1".parse().unwrap(),
    );
    join(&f.s, &f.host, &honest, &f.room).await;
}

#[tokio::test]
async fn remembering_addresses_has_an_end() {
    let s = server();
    for i in 0..30_000 {
        let c = Client::detached(i as u64, address(i));
        send(
            &s,
            &c,
            "join_room",
            pb::JoinRoomPayload {
                room_code: "AAAAAAAA".into(),
                username: "x".into(),
                ..Default::default()
            },
        )
        .await;
    }
    assert!(
        s.remembered_addresses() <= 10_000,
        "{}",
        s.remembered_addresses()
    );
}

#[test]
fn a_home_counts_as_one_ipv6_address() {
    let nets = &Config::from_lookup(|_| None).unwrap().trusted_proxies;
    let source = |forwarded| request_source("127.0.0.1:1".parse().unwrap(), Some(forwarded), nets);
    assert_eq!(
        source("2001:db8:1:2:3:4:5:6"),
        source("2001:db8:1:2:ffff::1")
    );
    assert_ne!(source("2001:db8:1:2::1"), source("2001:db8:1:3::1"));
    assert_eq!(source("::ffff:203.0.113.7").to_string(), "203.0.113.7");
    assert_ne!(source("203.0.113.7"), source("203.0.113.8"));
}

#[tokio::test]
async fn one_address_cannot_fill_the_server_with_rooms() {
    let s = server();
    let source = address(1);
    let mut made = 0;
    let mut last = String::new();
    for i in 0..30 {
        s.forget_room_creation();
        let c = client_from(&s, &format!("c{i}"), UaTier::Allow, source);
        send(
            &s,
            &c,
            "create_room",
            pb::CreateRoomPayload {
                username: "x".into(),
                ..Default::default()
            },
        )
        .await;
        let answer = next(&c);
        if answer.msg_type == "room_created" {
            made += 1;
        } else {
            last = answer.decode_payload::<pb::ErrorPayload>().unwrap().code;
        }
        // Without a connection the rooms stay reserved for 15 minutes.
        s.remove_client(&c).await;
    }
    assert_eq!((made, last.as_str()), (20, "too_many_rooms"));
    let other = client_from(&s, "other", UaTier::Allow, address(2));
    create(&s, &other).await;
    // Once the rooms are gone, the address may make new ones.
    s.sweep_rooms(s.now_ms() + 900_002).await;
    let c = client_from(&s, "again", UaTier::Allow, source);
    create(&s, &c).await;
}

#[tokio::test]
async fn the_server_has_room_for_300_rooms() {
    let s = server();
    for i in 0..300 {
        let c = client_from(&s, &format!("c{i}"), UaTier::Allow, address(i));
        create(&s, &c).await;
    }
    let c = client_from(&s, "late", UaTier::Allow, address(999));
    send(
        &s,
        &c,
        "create_room",
        pb::CreateRoomPayload {
            username: "x".into(),
            ..Default::default()
        },
    )
    .await;
    assert_eq!(refusal(&c).code, "room_limit_reached");
    // They are saved in several parts, and none is forgotten.
    s.save_state().await.unwrap();
    assert_eq!(s.store.load().unwrap().rooms.len(), 300);
}

#[tokio::test]
async fn a_quiet_room_ends_after_twelve_hours() {
    let f = room_fixture().await;
    let hour = 3_600_000;
    f.s.sweep_rooms(f.s.now_ms() + 12 * hour - 60_000).await;
    assert!(f.host.take_message().is_none());
    // Pings and pongs do not count as doing something.
    send(&f.s, &f.host, "ping", pb::PingPayload::default()).await;
    f.s.sweep_rooms(f.s.now_ms() + 12 * hour + 1).await;
    for c in [&f.host, &f.guest] {
        assert_eq!(typed::<pb::KickedPayload>(c, "kicked").code, "closed");
    }
    assert!(f.s.registry.read().rooms.is_empty());
}

#[tokio::test]
async fn a_guest_cannot_push_the_host_out_with_messages() {
    let f = room_fixture().await;
    negotiate(&f.s, &client(&f.s, "x", UaTier::Allow), &[]).await;
    // Suggest, withdraw by leaving, join again: whatever strangers do, the host's list of unread
    // messages keeps room for the messages that matter.
    let mut refused = 0;
    for i in 0..600 {
        let c = client_from(&f.s, &format!("n{i}"), UaTier::Allow, address(i));
        ask_to_join(&f.s, &c, &f.room).await;
        if let Some(message) = c.take_message() {
            let p: pb::ErrorPayload = wire::decode_request(message)
                .unwrap()
                .decode_payload()
                .unwrap();
            assert!(
                ["host_busy", "too_many_pending"].contains(&p.code.as_str()),
                "{}",
                p.code
            );
            assert!(c.pending_room().is_none());
            refused += 1;
        }
        raw(&f.s, &c, "leave_room", []).await;
        drain(&c);
    }
    assert!(refused > 200, "{refused}");
    assert!(!f.host.is_closed());
    assert!(f.room.inner.read().is_host(&f.host));
    // Once the host has read them, everything works again.
    drain(&f.host);
    let c = client_from(&f.s, "calm", UaTier::Allow, address(9999));
    join(&f.s, &f.host, &c, &f.room).await;
}

#[tokio::test]
async fn one_address_cannot_ask_to_join_all_the_time() {
    let f = room_fixture().await;
    let mut codes = Vec::new();
    for i in 0..45 {
        let c = client_from(&f.s, &format!("n{i}"), UaTier::Allow, address(7));
        ask_to_join(&f.s, &c, &f.room).await;
        codes.extend(c.take_message().map(|m| {
            wire::decode_request(m)
                .unwrap()
                .decode_payload::<pb::ErrorPayload>()
                .unwrap()
                .code
        }));
        raw(&f.s, &c, "leave_room", []).await;
        drain(&f.host);
    }
    assert_eq!(codes, vec!["rate_limited"; 5]);
}

#[tokio::test]
async fn guests_cannot_flood_the_host_with_buttons_or_songs() {
    let f = room_fixture().await;
    f.room.inner.write().settings.guests_control = true;
    let host = client(&f.s, "new", UaTier::Allow);
    negotiate(&f.s, &host, &["guest_actions"]).await;
    reconnect(&f.s, &host, &f.host_token).await;
    drain(&host);
    drain(&f.guest);
    for i in 0..12 {
        send(
            &f.s,
            &f.guest,
            "guest_action",
            pb::GuestActionPayload {
                action: "next".into(),
                ..Default::default()
            },
        )
        .await;
        assert_eq!(drain(&host).len(), usize::from(i < 10), "{i}");
    }
    assert!((1..=5000).contains(&refusal(&f.guest).retry_after_ms));
    drain(&f.guest);
    let mut accepted = 0;
    for i in 0..70 {
        suggest(&f.s, &f.guest, &format!("s{i}")).await;
        accepted += drain(&host).len();
        f.room.inner.write().suggestions.clear();
    }
    assert_eq!(accepted, 60);
    assert_eq!(refusal(&f.guest).code, "rate_limited");
}

#[tokio::test]
async fn returning_all_the_time_is_slowed_down() {
    let f = room_fixture().await;
    let mut last = String::new();
    for i in 0..25 {
        let c = client(&f.s, &format!("r{i}"), UaTier::Allow);
        reconnect(&f.s, &c, &f.guest_token).await;
        last = next(&c).msg_type;
        assert_eq!(last, if i < 20 { "reconnected" } else { "error" }, "{i}");
        drain(&f.host);
    }
    assert_eq!(last, "error");
}

#[tokio::test]
async fn a_token_gives_one_seat_and_the_older_connection_learns_why_it_ends() {
    let running = Running::start(UaPolicy::default()).await;
    let mut first = running.connect("a").await;
    first
        .send(binary(
            "create_room",
            &pb::CreateRoomPayload {
                username: "Anna".into(),
                ..Default::default()
            },
            1,
        ))
        .await
        .unwrap();
    let made: pb::RoomCreatedPayload = next_message(&mut first).await.decode_payload().unwrap();
    let mut second = running.connect("a").await;
    second
        .send(binary(
            "reconnect",
            &pb::ReconnectPayload {
                session_token: made.session_token.clone(),
            },
            2,
        ))
        .await
        .unwrap();
    let p: pb::ReconnectedPayload = next_message(&mut second).await.decode_payload().unwrap();
    assert!(p.is_host);
    let Frame::Close(Some(frame)) = next_frame(&mut first).await else {
        panic!("expected a close frame")
    };
    assert_eq!(
        (u16::from(frame.code), frame.reason.as_str()),
        (4001, "replaced")
    );
    // A token that is one character off is nobody's.
    let mut third = running.connect("a").await;
    let mut wrong = made.session_token;
    wrong.replace_range(..1, if wrong.starts_with('0') { "1" } else { "0" });
    third
        .send(binary(
            "reconnect",
            &pb::ReconnectPayload {
                session_token: wrong,
            },
            3,
        ))
        .await
        .unwrap();
    let p: pb::ErrorPayload = next_message(&mut third).await.decode_payload().unwrap();
    assert_eq!(p.code, "session_not_found");
    running.stop().await;
}

/// The bytes of a message that expands to `size` zeros.
fn bomb(kind: &str, size: usize) -> Bytes {
    let mut encoder = GzEncoder::new(Vec::new(), Compression::best());
    encoder.write_all(&vec![0; size]).unwrap();
    pb::Envelope {
        r#type: kind.into(),
        payload: encoder.finish().unwrap().into(),
        compressed: true,
        request_id: 91,
    }
    .encode_to_vec()
    .into()
}

#[tokio::test]
async fn only_the_host_may_send_large_messages() {
    let f = room_fixture().await;
    let outside = client(&f.s, "outside", UaTier::Allow);
    for (c, size, code) in [
        (&outside, 32 * 1024 + 1, "message_too_large"),
        (&f.guest, 32 * 1024 + 1, "message_too_large"),
        (&f.guest, 32 * 1024, "invalid_payload"),
        (&f.host, 256 * 1024 + 1, "message_too_large"),
        (&f.host, 256 * 1024, "invalid_payload"),
        (&f.host, 64 * 1024 * 1024, "message_too_large"),
    ] {
        f.s.handle_message(c, bomb("kick_user", size), 0).await;
        assert_eq!(refusal(c).code, code, "{size}");
    }
}

#[tokio::test]
async fn an_unfinished_message_cannot_hold_much_memory() {
    let running = Running::start(UaPolicy::default()).await;
    let part = |size: usize, kind, last| {
        Frame::Frame(Part::message(vec![0; size], OpCode::Data(kind), last))
    };
    let gone = || running.server.registry.read().clients.is_empty();
    // In one piece, whose length already says too much.
    let mut socket = running.connect("a").await;
    let _ = socket.send(Frame::Binary(vec![0; 24 * 1024].into())).await;
    until(gone).await;
    // In many pieces, with pings between them to look alive.
    let mut socket = running.connect("a").await;
    let _ = socket.send(part(1024, Data::Binary, false)).await;
    for _ in 0..40 {
        let _ = socket.send(Frame::Ping(Bytes::from_static(b"alive"))).await;
        let _ = socket.send(part(1024, Data::Continue, false)).await;
    }
    until(gone).await;
    // A host may send a whole queue, but nothing beyond.
    let mut socket = running.connect("a").await;
    socket
        .send(binary(
            "create_room",
            &pb::CreateRoomPayload {
                username: "Anna".into(),
                ..Default::default()
            },
            1,
        ))
        .await
        .unwrap();
    next_message(&mut socket).await;
    let queue = (0..400)
        .map(|i| pb::TrackInfo {
            id: format!("track_{i}"),
            title: "x".repeat(200),
            ..Default::default()
        })
        .collect();
    let p = pb::PlaybackActionPayload {
        action: "sync_queue".into(),
        queue,
        ..Default::default()
    };
    socket.send(binary("playback_action", &p, 0)).await.unwrap();
    let p: pb::PlaybackActionPayload = next_message(&mut socket).await.decode_payload().unwrap();
    assert_eq!(p.queue.len(), 400);
    let _ = socket.send(Frame::Binary(vec![0; 129 * 1024].into())).await;
    until(gone).await;
    running.stop().await;
}

#[tokio::test]
async fn pongs_alone_never_add_up_to_a_large_message() {
    let running = Running::start(UaPolicy::default()).await;
    let mut socket = running.connect("a").await;
    for _ in 0..200 {
        socket.send(Frame::Pong(vec![7; 120].into())).await.unwrap();
    }
    socket
        .send(binary("ping", &pb::PingPayload::default(), 5))
        .await
        .unwrap();
    assert_eq!(next_message(&mut socket).await.msg_type, "pong");
    running.stop().await;
}

#[tokio::test]
async fn bytes_are_limited_like_messages() {
    let running = Running::start(UaPolicy::default()).await;
    let mut socket = running.connect("a").await;
    // 50 messages, fewer than 60, with 750 KB.
    for id in 1..=50 {
        let mut p = Vec::from([0x9a, 0x3f]);
        prost::encoding::encode_varint(15_000, &mut p);
        p.extend(vec![0; 15_000]);
        socket
            .send(Frame::Binary(wire::encode_envelope("ping", p, id, false)))
            .await
            .unwrap();
    }
    // An answer to a ping replaces one that has not left yet and goes before the error.
    let mut answered = 0;
    loop {
        let message = next_message(&mut socket).await;
        if message.msg_type == "error" {
            break;
        }
        answered = message.request_id;
    }
    assert!((30..45).contains(&answered), "{answered}");
    running.stop().await;
}

#[tokio::test]
async fn unread_messages_have_a_limit_for_one_and_for_all() {
    let s = server();
    let c = client(&s, "one", UaTier::Allow);
    assert!(c.enqueue(vec![0; 1024 * 1024].into()));
    assert!(!c.enqueue(vec![0].into()) && c.is_closed());
    c.take_message();
    let all = (0..200)
        .map(|i| client(&s, &format!("c{i}"), UaTier::Allow))
        .collect::<Vec<_>>();
    for c in &all {
        for _ in 0..4 {
            c.enqueue(vec![0; 200 * 1024].into());
        }
    }
    let closed = all.iter().filter(|c| c.is_closed()).count();
    assert!((100..200).contains(&closed), "{closed}");
    // A client that reads is not made to pay for the others.
    let calm = client(&s, "calm", UaTier::Allow);
    assert!(calm.enqueue(vec![0; 1000].into()));
    for c in &all {
        s.remove_client(c).await;
    }
    drop(all);
    assert!(calm.enqueue(vec![0; 200 * 1024].into()));
}

#[tokio::test]
async fn half_open_connections_are_limited_and_leave_soon() {
    let mut config = Config::from_lookup(|_| None).unwrap();
    assert_eq!(config.header_timeout, Duration::from_secs(10));
    config.header_timeout = Duration::from_millis(1500);
    let running = Running::start_with(config, UaPolicy::default()).await;
    // Everybody inside when the flood comes stays inside.
    let mut socket = running.connect("a").await;
    let mut held = Vec::new();
    for _ in 0..600 {
        let mut stream = running.tcp().await;
        let _ = stream.write_all(b"GET /ws HTTP/1.1\r\nHost: x\r\n").await;
        held.push(stream);
    }
    assert_eq!(running.server.registry.read().connections, 1);
    socket
        .send(binary("ping", &pb::PingPayload::default(), 1))
        .await
        .unwrap();
    assert_eq!(next_message(&mut socket).await.msg_type, "pong");
    // The 501st is turned away at once, the others when they have said nothing for too long.
    let mut byte = [0];
    let refused = held.last_mut().unwrap().read(&mut byte);
    assert!(!matches!(within(refused).await, Ok(1..)));
    let mut rest = Vec::new();
    let _ = within(held[0].read_to_end(&mut rest)).await;
    drop(held);
    let mut late = running.connect("a").await;
    late.send(binary("ping", &pb::PingPayload::default(), 1))
        .await
        .unwrap();
    assert_eq!(next_message(&mut late).await.msg_type, "pong");
    running.stop().await;
}

#[tokio::test]
async fn long_headers_are_refused() {
    let running = Running::start(UaPolicy::default()).await;
    let answer = running
        .request(
            "GET",
            "/health",
            &format!("X-Long: {}\r\n", "x".repeat(20_000)),
        )
        .await;
    assert!(answer.starts_with("HTTP/1.1 431"), "{answer}");
    running.stop().await;
}

#[tokio::test]
async fn a_message_nested_a_thousand_times_is_refused() {
    let f = room_fixture().await;
    for (open, close) in [(0x3b, 0x3c), (0x7b, 0x7c)] {
        let mut deep = vec![open; 1000];
        deep.extend(vec![close; 1000]);
        for kind in [
            "ping",
            "playback_action",
            "client_capabilities",
            "suggest_track",
        ] {
            raw(&f.s, &f.host, kind, &deep).await;
            assert_eq!(refusal(&f.host).code, "invalid_payload", "{kind}");
        }
        f.s.handle_message(&f.host, deep.into(), 0).await;
        assert_eq!(refusal(&f.host).code, "invalid_message");
    }
}

#[tokio::test]
async fn names_and_titles_arrive_clean_everywhere() {
    let f = room_fixture().await;
    let evil = "An\u{202e}na\n\u{200b}\u{0}";
    let c = client(&f.s, "evil", UaTier::Allow);
    send(
        &f.s,
        &c,
        "join_room",
        pb::JoinRoomPayload {
            room_code: f.room.code.clone(),
            username: evil.into(),
            ..Default::default()
        },
    )
    .await;
    assert_eq!(
        typed::<pb::JoinRequestPayload>(&f.host, "join_request").username,
        "Anna"
    );
    approve(&f.s, &f.host, "evil".into()).await;
    assert_eq!(
        typed::<pb::UserJoinedPayload>(&f.host, "user_joined").username,
        "Anna"
    );
    drain(&f.guest);
    drain(&c);
    let megabyte = "x".repeat(1024 * 1024);
    let song = pb::TrackInfo {
        id: "a".into(),
        title: evil.into(),
        artist: megabyte.clone(),
        album: "a\u{2066}b".into(),
        thumbnail: "https://i.scdn.co@example.org/image/00000000000000000000000000000000".into(),
        suggested_by: evil.into(),
        isrc: "<script>".into(),
        explicit: 9,
        added_by: "a b".into(),
        ..Default::default()
    };
    let p = pb::PlaybackActionPayload {
        action: "change_track".into(),
        track_info: Some(song),
        queue_title: format!("My{evil}"),
        replace_queue: true,
        ..Default::default()
    };
    // Too large as a whole.
    action(&f.s, &f.host, p.clone()).await;
    assert_eq!(refusal(&f.host).code, "message_too_large");
    let mut p = p;
    p.track_info.as_mut().unwrap().artist = "y".repeat(5000);
    action(&f.s, &f.host, p).await;
    let p: pb::PlaybackActionPayload = typed(&f.guest, "sync_playback");
    let song = p.track_info.unwrap();
    assert_eq!(
        (song.title.as_str(), song.artist.len(), song.album.as_str()),
        ("Anna", 200, "ab")
    );
    assert_eq!(
        (
            song.thumbnail.as_str(),
            song.isrc.as_str(),
            song.explicit,
            song.added_by.as_str()
        ),
        ("", "", 0, "")
    );
    assert_eq!(
        (song.suggested_by.as_str(), p.queue_title.as_str()),
        ("Anna", "MyAnna")
    );
    drain(&c);
    let kick = pb::KickUserPayload {
        user_id: "evil".into(),
        reason: format!("{evil}!"),
    };
    send(&f.s, &f.host, "kick_user", kick).await;
    assert_eq!(
        typed::<pb::KickedPayload>(&c, "kicked")
            .reason
            .lines()
            .count(),
        1
    );
}

#[tokio::test]
async fn names_that_are_only_spaces_and_shapes_nobody_sees_are_refused() {
    let s = server();
    for username in [
        "\u{3164}",
        "\u{200b}\u{200d}",
        "\u{2800}\u{a0}",
        "\u{e0041}",
    ] {
        let c = client(&s, "c", UaTier::Allow);
        send(
            &s,
            &c,
            "create_room",
            pb::CreateRoomPayload {
                username: username.into(),
                ..Default::default()
            },
        )
        .await;
        assert_eq!(refusal(&c).code, "invalid_username");
    }
}

#[tokio::test]
async fn spotifys_desktop_client_is_let_in_and_look_alikes_are_not() {
    let running = Running::start(UaPolicy::default()).await;
    let upgrade = "Connection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n";
    for (origin, status) in [
        ("https://xpui.app.spotify.com", "101"),
        ("http://xpui.app.spotify.com", "403"),
        ("https://xpui.app.spotify.com:444", "403"),
        ("https://xpui.app.spotify.com.example.org", "403"),
        ("https://a@xpui.app.spotify.com", "403"),
        ("https://xpui.app.spotify.com@example.org", "403"),
        ("https://open.spotify.com", "403"),
        ("https://xpui.app.spotify.com/x", "403"),
        ("null", "403"),
    ] {
        let mut stream = running.tcp().await;
        stream
            .write_all(
                format!("GET /ws HTTP/1.1\r\nHost: x\r\nOrigin: {origin}\r\n{upgrade}\r\n")
                    .as_bytes(),
            )
            .await
            .unwrap();
        let mut answer = [0; 12];
        within(stream.read_exact(&mut answer)).await.unwrap();
        assert_eq!(&answer[9..], status.as_bytes(), "{origin}");
    }
    running.stop().await;
}

#[tokio::test]
async fn joining_and_leaving_leaves_nothing_behind() {
    let f = room_fixture().await;
    f.s.save_state().await.unwrap();
    for i in 0..500 {
        let c = client_from(&f.s, &format!("n{i}"), UaTier::Allow, address(i));
        ask_to_join(&f.s, &c, &f.room).await;
        if i % 2 == 0 {
            approve(&f.s, &f.host, c.id()).await;
            suggest(&f.s, &c, "song").await;
            if i % 4 == 0 {
                let kick = pb::KickUserPayload {
                    user_id: c.id(),
                    reason: String::new(),
                };
                send(&f.s, &f.host, "kick_user", kick).await;
            } else {
                raw(&f.s, &c, "leave_room", []).await;
            }
        }
        f.s.remove_client(&c).await;
        drain(&f.host);
        drain(&f.guest);
    }
    let registry = f.s.registry.read();
    let inner = f.room.inner.read();
    assert_eq!(
        (
            registry.rooms.len(),
            registry.tokens.len(),
            registry.clients.len()
        ),
        (1, 2, 2)
    );
    assert_eq!(
        (
            inner.members.len(),
            inner.pending_joins.len(),
            inner.suggestions.len()
        ),
        (2, 0, 0)
    );
    // Only the marks of removed people stay, and not without end.
    assert_eq!(inner.removed.len(), 100);
}

#[tokio::test]
async fn a_damaged_room_does_not_keep_the_others_away() {
    let f = room_fixture().await;
    f.s.save_state().await.unwrap();
    let broken = metroserver::store::SavedRoom {
        metadata: b"{".to_vec(),
        queue: None,
    };
    let changes = metroserver::store::Changes {
        rooms: vec![("BROKEN".into(), broken)],
        removed: Vec::new(),
        flushed_at_ms: 1,
    };
    f.s.store.save(&changes).unwrap();
    let s = Server::new(f.s.config.clone(), f.s.store.clone(), UaPolicy::default());
    s.load_state().await.unwrap();
    assert_eq!(
        s.registry.read().rooms.keys().collect::<Vec<_>>(),
        [&f.room.code]
    );
    // The next save clears it away.
    s.save_state().await.unwrap();
    assert_eq!(s.store.load().unwrap().rooms.len(), 1);
}

#[tokio::test]
async fn random_bytes_and_messages_in_the_wrong_order_never_end_the_server() {
    let running = Running::start(UaPolicy::default()).await;
    let types = [
        "create_room",
        "join_room",
        "leave_room",
        "approve_join",
        "reject_join",
        "playback_action",
        "buffer_ready",
        "kick_user",
        "transfer_host",
        "ping",
        "request_sync",
        "reconnect",
        "suggest_track",
        "approve_suggestion",
        "reject_suggestion",
        "client_capabilities",
        "room_settings",
        "guest_action",
        "ack",
        "",
    ];
    let s = &running.server;
    let mut seed = 0x2545_f491_4f6c_dd1d_u64;
    let mut random = move || {
        seed ^= seed << 13;
        seed ^= seed >> 7;
        seed ^= seed << 17;
        seed as usize
    };
    let mut clients = Vec::new();
    for i in 0..20_000 {
        if clients.len() < 6 || random() % 400 == 0 {
            clients.push(client_from(s, &format!("f{i}"), UaTier::Allow, address(i)));
        }
        let c = clients[random() % clients.len()].clone();
        let mut payload = match random() % 4 {
            0 => pb::CreateRoomPayload {
                username: "Anna".into(),
                ..Default::default()
            }
            .encode_to_vec(),
            1 => pb::PlaybackActionPayload {
                action: ["play", "change_track", "queue_add"][random() % 3].into(),
                track_info: Some(track("a")),
                ..Default::default()
            }
            .encode_to_vec(),
            2 => pb::JoinRoomPayload {
                room_code: s
                    .registry
                    .read()
                    .rooms
                    .keys()
                    .next()
                    .cloned()
                    .unwrap_or_default(),
                username: "Bo".into(),
                ..Default::default()
            }
            .encode_to_vec(),
            _ => (0..random() % 40).map(|_| random() as u8).collect(),
        };
        if random() % 3 == 0 && !payload.is_empty() {
            let at = random() % payload.len();
            payload[at] = random() as u8;
        }
        raw(s, &c, types[random() % types.len()], payload).await;
        drain(&c);
        if random() % 500 == 0 {
            let at = random() % clients.len();
            s.remove_client(&clients.swap_remove(at)).await;
        }
    }
    let mut socket = running.connect("a").await;
    socket
        .send(binary("ping", &pb::PingPayload::default(), 1))
        .await
        .unwrap();
    assert_eq!(next_message(&mut socket).await.msg_type, "pong");
    drop(socket.next());
    drop(clients);
}

#[tokio::test]
async fn a_policy_of_no_trusted_proxy_counts_the_neighbour() {
    let config =
        Config::from_lookup(|name| (name == "TRUSTED_PROXY_CIDRS").then(String::new)).unwrap();
    let s = Server::new(
        config,
        Arc::new(Store::open_in_memory().unwrap()),
        UaPolicy::default(),
    );
    assert_eq!(
        request_source(
            "127.0.0.1:1".parse().unwrap(),
            Some("203.0.113.1"),
            &s.config.trusted_proxies
        ),
        LOCAL
    );
}

#[tokio::test]
async fn a_queue_that_was_replaced_is_not_kept() {
    let f = room_fixture().await;
    let sync = |id: &str| pb::PlaybackActionPayload {
        action: "sync_queue".into(),
        queue: vec![track(id)],
        ..Default::default()
    };
    action(&f.s, &f.host, sync("a")).await;
    f.s.save_state().await.unwrap();
    let song = Arc::downgrade(&f.room.inner.read().state.queue[0]);
    action(&f.s, &f.host, sync("b")).await;
    assert!(song.upgrade().is_none());
    // And the new one is still noticed as a change.
    f.s.save_state().await.unwrap();
    let saved = f.s.store.load().unwrap();
    f.s.save_state().await.unwrap();
    assert_eq!(f.s.store.load().unwrap().rooms, saved.rooms);
    let queue = wire::decode_request(saved.rooms[0].2.clone().into()).unwrap();
    let queue: pb::SyncStatePayload = queue.decode_payload().unwrap();
    assert_eq!(ids(&queue.queue), ["b"]);
}
