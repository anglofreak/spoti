// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

//! What a review of the finished server found: faults that only show under load, when requests
//! cross, or when somebody uses the limits against others. Each test failed before its repair.

mod common;

use bytes::Bytes;
use common::*;
use futures_util::{SinkExt, StreamExt};
use metroserver::{
    client::Client,
    config::{Config, MAX_UNREAD_BYTES},
    policy::{UaPolicy, UaTier},
    server::Server,
    store::Store,
    wire::pb,
};
use std::{
    net::IpAddr,
    sync::{Arc, atomic::Ordering},
    time::{Duration, Instant},
};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio_tungstenite::tungstenite::Message as Frame;

fn address(n: usize) -> IpAddr {
    IpAddr::from([10, (n >> 16) as u8, (n >> 8) as u8, n as u8])
}

/// Joining, saving and making rooms take the same locks. In a different order they would wait for
/// each other for ever, and the whole server with them.
#[test]
fn joining_saving_and_making_rooms_never_wait_for_each_other() {
    let (done, finished) = std::sync::mpsc::channel();
    std::thread::spawn(move || {
        let threads = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(6)
            .enable_all()
            .build()
            .unwrap();
        threads.block_on(async {
            let f = room_fixture().await;
            let mut tasks = Vec::new();
            for task in 0..3 {
                let (s, room, host) = (f.s.clone(), f.room.clone(), f.host.clone());
                tasks.push(tokio::spawn(async move {
                    for i in 0..5_000 {
                        let from = address(task * 100_000 + i);
                        let c = client_from(&s, "x", UaTier::Allow, from);
                        ask_to_join(&s, &c, &room).await;
                        s.remove_client(&c).await;
                        drain(&host);
                    }
                }));
            }
            for task in 3..5 {
                let s = f.s.clone();
                tasks.push(tokio::spawn(async move {
                    for i in 0..5_000 {
                        let from = address(task * 100_000 + i);
                        let c = client_from(&s, "y", UaTier::Allow, from);
                        create(&s, &c).await;
                        raw(&s, &c, "leave_room", []).await;
                        s.remove_client(&c).await;
                    }
                }));
            }
            let (s, host) = (f.s.clone(), f.host.clone());
            tasks.push(tokio::spawn(async move {
                for _ in 0..300 {
                    send(
                        &s,
                        &host,
                        "room_settings",
                        pb::RoomSettingsPayload {
                            settings: Some(pb::RoomSettings::default()),
                        },
                    )
                    .await;
                    s.save_state().await.unwrap();
                }
            }));
            for task in tasks {
                task.await.unwrap();
            }
        });
        done.send(()).unwrap();
    });
    finished
        .recv_timeout(Duration::from_secs(60))
        .expect("the server stands still");
}

fn refusal(c: &Client) -> pb::ErrorPayload {
    typed(c, "error")
}
/// A queue of nearly 100 KiB that compression cannot shorten much.
fn large_queue() -> Vec<pb::TrackInfo> {
    let mut state = 0x9e37_79b9_7f4a_7c15_u64;
    let mut hex = || {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        format!("{state:016x}")
    };
    (0..395)
        .map(|i| pb::TrackInfo {
            id: format!("s{i}"),
            title: (0..12).map(|_| hex()).collect(),
            ..Default::default()
        })
        .collect()
}
fn act(action: &str) -> pb::PlaybackActionPayload {
    pb::PlaybackActionPayload {
        action: action.into(),
        track_id: "nothing".into(),
        ..Default::default()
    }
}

/// A message of 60 bytes sends the whole queue to everybody. Without a limit, one address with a
/// room full of its own guests could use up the connection of the house.
#[tokio::test]
async fn small_messages_cannot_send_the_queue_all_the_time() {
    let f = room_fixture().await;
    let queue = large_queue();
    let sync = pb::PlaybackActionPayload {
        queue: queue.clone(),
        ..act("sync_queue")
    };
    action(&f.s, &f.host, sync).await;
    let (mut bytes, mut refused) = (0, None);
    for _ in 0..300 {
        action(&f.s, &f.host, act("queue_remove")).await;
        while let Some(message) = f.guest.take_message() {
            bytes += message.len();
        }
        while let Some(message) = f.host.take_message() {
            let message = metroserver::wire::decode_request(message).unwrap();
            if message.msg_type == "error" {
                refused = message.decode_payload::<pb::ErrorPayload>();
            }
        }
    }
    assert!(bytes < 3 * 1024 * 1024, "{bytes} bytes for one guest");
    let refused = refused.expect("a refusal");
    assert_eq!(refused.code, "rate_limited");
    assert!((1..=3000).contains(&refused.retry_after_ms), "{refused:?}");
    // The queue is as it was, and what does not send it still works.
    assert_eq!(f.room.inner.read().state.queue.len(), queue.len());
    let change = pb::PlaybackActionPayload {
        volume: 0.5,
        ..act("set_volume")
    };
    action(&f.s, &f.host, change).await;
    assert_eq!(drain(&f.guest), ["sync_playback"]);
}

/// Twenty changes in a row, each with 200 usual songs: somebody who looks for the right song.
#[tokio::test]
async fn an_ordinary_host_never_meets_that_limit() {
    let f = room_fixture().await;
    let queue = (0..200)
        .map(|i| pb::TrackInfo {
            id: format!("spotify:track:{i:022}"),
            title: "A title of ordinary length".into(),
            artist: "Somebody and Somebody Else".into(),
            album: "An album of ordinary length".into(),
            thumbnail: format!("https://i.scdn.co/image/ab67616d0000b273{i:024}"),
            ..Default::default()
        })
        .collect::<Vec<_>>();
    for i in 0..40 {
        let next = pb::PlaybackActionPayload {
            track_info: Some(track(&format!("{i}"))),
            queue: queue.clone(),
            ..act("change_track")
        };
        action(&f.s, &f.host, next).await;
        assert_eq!(drain(&f.host), ["sync_playback"], "{i}");
        drain(&f.guest);
    }
}

/// The host has lost the connection for a moment and comes back to a full queue and a hundred
/// waiting songs. Strangers who do not read must not be able to cut that connection off again,
/// because after 30 seconds one of the guests leads.
#[tokio::test]
async fn strangers_who_do_not_read_cannot_keep_the_host_away() {
    let f = room_fixture().await;
    let sync = pb::PlaybackActionPayload {
        queue: large_queue(),
        ..act("sync_queue")
    };
    action(&f.s, &f.host, sync).await;
    let long = |i: usize| pb::TrackInfo {
        id: format!("{i:0200}"),
        title: format!("{i:0200}"),
        artist: format!("{i:0200}"),
        album: format!("{i:0200}"),
        ..Default::default()
    };
    for seat in 0..10 {
        let c = client_from(&f.s, &format!("g{seat}"), UaTier::Allow, address(seat));
        drain(&f.host);
        join(&f.s, &f.host, &c, &f.room).await;
        for i in 0..10 {
            let track_info = Some(long(seat * 10 + i));
            let p = pb::SuggestTrackPayload { track_info };
            send(&f.s, &c, "suggest_track", p).await;
        }
        drain(&f.guest);
    }
    f.s.remove_client(&f.host).await;
    // 32 connections of one stranger.
    let strangers = (0..32)
        .map(|i| client_from(&f.s, &format!("n{i}"), UaTier::Allow, address(5000)))
        .collect::<Vec<_>>();
    for _ in 0..10 {
        for c in &strangers {
            c.enqueue(vec![0; 100 * 1024].into());
        }
    }
    // They stop just before anybody is cut off, so that the next one to receive something is.
    let unread = || f.s.unread.load(Ordering::Relaxed);
    for c in strangers.iter().cycle().take(32 * 100) {
        let left = MAX_UNREAD_BYTES.saturating_sub(unread());
        if !c.is_closed() && left > 0 {
            c.enqueue(vec![0; left.min(4096)].into());
        }
    }
    assert_eq!(unread(), MAX_UNREAD_BYTES);
    let back = client(&f.s, "back", UaTier::Allow);
    negotiate(&f.s, &back, &[]).await;
    reconnect(&f.s, &back, &f.host_token).await;
    assert!(!back.is_closed(), "the host was cut off");
    assert_eq!(drain(&back).len(), 101);
    assert!(f.room.inner.read().is_host(&back));
}

/// The rooms of one home with many IPv6 networks: more addresses than the server has rooms.
fn network(n: usize) -> IpAddr {
    format!("2001:db8:7:{n:x}::").parse().unwrap()
}
async fn new_room_from(s: &Server, source: IpAddr) -> Arc<Client> {
    let c = client_from(s, "c", UaTier::Allow, source);
    create(s, &c).await;
    c
}

#[tokio::test]
async fn somebody_with_many_addresses_cannot_keep_all_rooms() {
    let s = server();
    // An ordinary room, and somebody who has just made one and waits for friends.
    let host = new_room_from(&s, address(1)).await;
    let guest = client_from(&s, "guest", UaTier::Allow, address(2));
    join(&s, &host, &guest, &host.room().unwrap()).await;
    let waiting = new_room_from(&s, address(3)).await;
    let mut occupied = Vec::new();
    for i in 0..298 {
        occupied.push(new_room_from(&s, network(i)).await);
    }
    assert_eq!(s.registry.read().rooms.len(), 300);
    for i in 10..60 {
        new_room_from(&s, address(i)).await;
    }
    let ended = occupied.iter().filter(|c| c.room().is_none()).count();
    assert_eq!(ended, 50);
    assert_eq!(s.registry.read().rooms.len(), 300);
    let ended = occupied.iter().find(|c| c.room().is_none()).unwrap();
    assert_eq!(typed::<pb::KickedPayload>(ended, "kicked").code, "closed");
    for c in [&host, &guest, &waiting] {
        assert!(c.room().is_some() && c.take_message().is_none());
    }
}

#[tokio::test]
async fn a_forgotten_room_gives_way_but_never_one_with_company() {
    let s = server();
    let mut rooms = Vec::new();
    for i in 0..300 {
        rooms.push(new_room_from(&s, address(i)).await);
    }
    let guest = client_from(&s, "guest", UaTier::Allow, address(999));
    join(&s, &rooms[7], &guest, &rooms[7].room().unwrap()).await;
    let an_hour_ago = s.now_ms() - 3_600_000;
    for quiet in [7, 8] {
        rooms[quiet].room().unwrap().inner.write().active_at = an_hour_ago;
    }
    new_room_from(&s, address(1000)).await;
    let gone = (0..300).filter(|i| rooms[*i].room().is_none());
    assert_eq!(gone.collect::<Vec<_>>(), [8]);
    let late = client_from(&s, "late", UaTier::Allow, address(1001));
    let username = "x".into();
    send(
        &s,
        &late,
        "create_room",
        pb::CreateRoomPayload {
            username,
            ..Default::default()
        },
    )
    .await;
    assert_eq!(refusal(&late).code, "room_limit_reached");
}

/// A server on which every place is taken: 1,500 connections of a home with many networks.
#[tokio::test]
async fn somebody_with_many_addresses_cannot_keep_everybody_out() {
    let running = Running::start(UaPolicy::default()).await;
    let s = &running.server;
    let inside = client_from(s, "inside", UaTier::Allow, address(1));
    let held = (0..1_499)
        .map(|i| client_from(s, "h", UaTier::Allow, network(i / 32)))
        .collect::<Vec<_>>();
    s.registry.write().connections = 1_500;
    let socket = running.connect("a").await;
    assert_eq!(held.iter().filter(|c| c.is_closed()).count(), 1);
    assert!(!inside.is_closed());
    drop(socket);
    // Among people with few connections each, nobody has to go.
    let running = Running::start(UaPolicy::default()).await;
    let s = &running.server;
    let held = (0..1_500)
        .map(|i| client_from(s, "h", UaTier::Allow, address(i / 4)))
        .collect::<Vec<_>>();
    s.registry.write().connections = 1_500;
    let answer = running.request("GET", "/ws", "").await;
    assert!(answer.starts_with("HTTP/1.1 503"), "{answer}");
    assert!(!held.iter().any(|c| c.is_closed()));
}

/// Pings and texts were read, answered and thrown away without end.
#[tokio::test]
async fn whoever_sends_far_too_much_is_not_read_for_a_while() {
    let running = Running::start(UaPolicy::default()).await;
    let mut socket = running.connect("a").await;
    for i in 0..1_300 {
        let frame = match i % 2 {
            0 => Frame::Text("x".into()),
            _ => Frame::Pong(Bytes::from_static(b"x")),
        };
        socket.feed(frame).await.unwrap();
    }
    let began = Instant::now();
    let ping = binary("ping", &pb::PingPayload::default(), 5);
    socket.send(ping).await.unwrap();
    assert_eq!(next_message(&mut socket).await.msg_type, "pong");
    assert!(began.elapsed() > Duration::from_millis(1500));
}

/// The person with the quickest answers leads when the host is away. An answer to a question that
/// was never asked is not one.
#[tokio::test]
async fn nobody_looks_closer_by_answering_too_early() {
    let mut config = Config::from_lookup(|_| None).unwrap();
    config.ping_interval = Duration::from_millis(200);
    let running = Running::start_with(config, UaPolicy::default()).await;
    let mut socket = running.connect("a").await;
    let client = || {
        let registry = running.server.registry.read();
        registry.clients.values().next().unwrap().clone()
    };
    let client = client();
    // The socket is not read, so nothing answers by itself.
    for _ in 0..30 {
        socket.send(Frame::Pong(Bytes::new())).await.unwrap();
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    assert_eq!(client.rtt_ms.load(Ordering::Relaxed), 0);
    // The real answer counts.
    while client.rtt_ms.load(Ordering::Relaxed) == 0 {
        within(socket.next()).await.unwrap().unwrap();
        let _ = tokio::time::timeout(Duration::from_millis(20), socket.next()).await;
    }
}

/// The host's app does not ask twice about an ID that it knows, so somebody who was declined or
/// removed could ask again without anybody noticing. The same ID in two rooms would also tell that
/// it is the same person.
#[tokio::test]
async fn every_request_and_every_room_gets_an_id_of_its_own() {
    let f = room_fixture().await;
    let c = client(&f.s, "first", UaTier::Allow);
    let mut seen = Vec::new();
    for round in 0..3 {
        ask_to_join(&f.s, &c, &f.room).await;
        let asked: pb::JoinRequestPayload = typed(&f.host, "join_request");
        let user_id = asked.user_id.clone();
        seen.push(asked.user_id);
        if round == 1 {
            approve(&f.s, &f.host, user_id.clone()).await;
            let reason = String::new();
            let kick = pb::KickUserPayload { user_id, reason };
            send(&f.s, &f.host, "kick_user", kick).await;
        } else {
            let reason = String::new();
            let reject = pb::RejectJoinPayload { user_id, reason };
            send(&f.s, &f.host, "reject_join", reject).await;
        }
        drain(&f.host);
        drain(&c);
    }
    seen.push(create(&f.s, &c).await.user_id);
    seen.sort();
    seen.dedup();
    assert_eq!(seen.len(), 4, "{seen:?}");
}

/// Two addresses in a request are as good as none, whichever comes first.
#[tokio::test]
async fn two_forwarded_addresses_count_as_the_neighbour() {
    let running = Running::start(UaPolicy::default()).await;
    let upgrade = "Connection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n";
    for (named, expected) in [
        ("CF-Connecting-IP: 203.0.113.1\r\n", "203.0.113.1"),
        (
            "CF-Connecting-IP: 203.0.113.1\r\nCF-Connecting-IP: 203.0.113.2\r\n",
            "127.0.0.1",
        ),
        (
            "CF-Connecting-IP: 203.0.113.1, 203.0.113.2\r\n",
            "127.0.0.1",
        ),
        ("CF-Connecting-IP:\r\n", "127.0.0.1"),
        ("", "127.0.0.1"),
    ] {
        let mut stream = running.tcp().await;
        let request = format!("GET /ws HTTP/1.1\r\nHost: x\r\n{named}{upgrade}\r\n");
        stream.write_all(request.as_bytes()).await.unwrap();
        let mut answer = [0; 12];
        within(stream.read_exact(&mut answer)).await.unwrap();
        assert_eq!(&answer[9..], b"101", "{named}");
        within(async {
            loop {
                let sources = || {
                    let registry = running.server.registry.read();
                    let clients = registry.clients.values();
                    clients.map(|c| c.source.to_string()).collect::<Vec<_>>()
                };
                match &sources()[..] {
                    [one] => break assert_eq!(one, expected, "{named}"),
                    _ => tokio::time::sleep(Duration::from_millis(5)).await,
                }
            }
        })
        .await;
        drop(stream);
        within(async {
            while !running.server.registry.read().clients.is_empty() {
                tokio::time::sleep(Duration::from_millis(5)).await;
            }
        })
        .await;
    }
}

/// `/health` said "ok" as long as the program could still answer at all.
#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn the_health_check_notices_a_server_that_stands_still() {
    let running = Running::start(UaPolicy::default()).await;
    let answer = running.request("GET", "/health", "").await;
    assert!(answer.starts_with("HTTP/1.1 200"), "{answer}");
    let (release, held) = std::sync::mpsc::channel::<()>();
    let (holds, ready) = std::sync::mpsc::channel();
    let s = running.server.clone();
    let holder = std::thread::spawn(move || {
        let _registry = s.registry.write();
        holds.send(()).unwrap();
        let _ = held.recv();
    });
    ready.recv().unwrap();
    let answer = running.request("GET", "/health", "").await;
    release.send(()).unwrap();
    holder.join().unwrap();
    assert!(answer.starts_with("HTTP/1.1 503"), "{answer}");
}

/// Addresses are not saved, so after a restart nobody had made the rooms that came back, and one
/// address could have made twenty more after each of them.
#[tokio::test]
async fn rooms_count_for_their_address_again_after_a_restart() {
    let store = Arc::new(Store::open_in_memory().unwrap());
    let start = || {
        let config = Config::from_lookup(|_| None).unwrap();
        Server::new(config, store.clone(), UaPolicy::default())
    };
    let before = start();
    let host = client_from(&before, "host", UaTier::Allow, address(7));
    let made = create(&before, &host).await;
    before.save_state().await.unwrap();
    let after = start();
    after.load_state().await.unwrap();
    let host = client_from(&after, "host", UaTier::Allow, address(7));
    reconnect(&after, &host, &made.session_token).await;
    let room = host.room().unwrap();
    assert_eq!(room.inner.read().creator, Some(address(7)));
}
