// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

//! The largest load that strangers can make, against the program itself in a process of its own, so
//! that its memory can be measured. Takes about a minute each and needs Linux and many open files:
//! `ulimit -n 32768; cargo test --release --test worst_case -- --ignored --nocapture --test-threads 1`
#![cfg(target_os = "linux")]

mod common;
use common::*;
use flate2::{Compression, write::GzEncoder};
use futures_util::{SinkExt, StreamExt};
use metroserver::wire::pb;
use prost::Message as _;
use std::{
    path::PathBuf,
    process::{Child, Command, Stdio},
    sync::Arc,
    time::{Duration, Instant},
};
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::{TcpSocket, TcpStream},
    time::sleep,
};
use tokio_tungstenite::{
    WebSocketStream, client_async,
    tungstenite::{Message, client::IntoClientRequest as _},
};

type Socket = WebSocketStream<TcpStream>;

struct Program {
    child: Child,
    port: u16,
    folder: PathBuf,
}
impl Program {
    async fn start() -> Self {
        let free = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let port = free.local_addr().unwrap().port();
        drop(free);
        let folder = std::env::temp_dir().join(format!("worst-case-{port}"));
        std::fs::create_dir_all(&folder).unwrap();
        let program = std::env::var("CARGO_BIN_EXE_metroserver")
            .unwrap_or_else(|_| env!("CARGO_BIN_EXE_metroserver").into());
        let child = Command::new(program)
            .env("PORT", port.to_string())
            .env("DATABASE_FILE", folder.join("rooms.db"))
            .stdout(Stdio::null())
            .spawn()
            .unwrap();
        while TcpStream::connect(("127.0.0.1", port)).await.is_err() {
            sleep(Duration::from_millis(20)).await;
        }
        Self {
            child,
            port,
            folder,
        }
    }
    /// A line of /proc/<pid>/status in MB.
    fn memory(&self, line: &str) -> f64 {
        let status = std::fs::read_to_string(format!("/proc/{}/status", self.child.id())).unwrap();
        let value = status.lines().find(|l| l.starts_with(line)).unwrap();
        value
            .split_whitespace()
            .nth(1)
            .unwrap()
            .parse::<f64>()
            .unwrap()
            / 1024.0
    }
    fn database(&self) -> f64 {
        std::fs::metadata(self.folder.join("rooms.db"))
            .unwrap()
            .len() as f64
            / 1024.0
            / 1024.0
    }
    async fn connect(&self, number: usize) -> Socket {
        let mut request = format!("ws://127.0.0.1:{}/ws", self.port)
            .into_client_request()
            .unwrap();
        let address = format!(
            "10.{}.{}.{}",
            number >> 16,
            (number >> 8) & 255,
            number & 255
        );
        let headers = request.headers_mut();
        headers.insert("cf-connecting-ip", address.parse().unwrap());
        // The clients of the test share the memory for TCP with the server, which others do not.
        let socket = TcpSocket::new_v4().unwrap();
        socket.set_recv_buffer_size(16 * 1024).unwrap();
        let stream = socket.connect(([127, 0, 0, 1], self.port).into()).await;
        client_async(request, stream.unwrap()).await.unwrap().0
    }
    async fn finish(mut self) {
        assert!(
            self.child.try_wait().unwrap().is_none(),
            "the program ended"
        );
    }
}
/// Also when a test fails: the program would otherwise go on by itself.
impl Drop for Program {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
        let _ = std::fs::remove_dir_all(&self.folder);
    }
}
async fn answer(socket: &mut Socket, kind: &str) -> metroserver::wire::DecodedRequest {
    loop {
        let message = next_message(socket).await;
        if message.msg_type == kind {
            return message;
        }
    }
}
async fn round_trip(socket: &mut Socket) -> Duration {
    let began = Instant::now();
    let ping = binary("ping", &pb::PingPayload::default(), 1);
    socket.send(ping).await.unwrap();
    // Longer than `next_message` waits, so that a measurement shows how slow it was.
    while let Some(message) = socket.next().await {
        if matches!(message.unwrap(), Message::Binary(_)) {
            return began.elapsed();
        }
    }
    panic!("cut off");
}

/// Every room has the largest queue, nobody but the hosts reads, and the hosts send their queue
/// again and again.
#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
#[ignore = "a measurement for Linux"]
async fn full_rooms_in_which_nobody_reads() {
    const ROOMS: usize = 299;
    let program = Program::start().await;
    println!("empty: {:.1} MB", program.memory("VmRSS"));
    let mut bystander = program.connect(0).await;
    let (mut hosts, mut guests) = (Vec::new(), Vec::new());
    for room in 1..=ROOMS {
        let mut host = program.connect(room).await;
        let username = "Host".into();
        let create = pb::CreateRoomPayload {
            username,
            ..Default::default()
        };
        host.send(binary("create_room", &create, 1)).await.unwrap();
        let made: pb::RoomCreatedPayload = answer(&mut host, "room_created")
            .await
            .decode_payload()
            .unwrap();
        for seat in 1..=3 {
            let mut guest = program.connect(room + seat * 1000).await;
            let join = pb::JoinRoomPayload {
                room_code: made.room_code.clone(),
                username: "Guest".into(),
                ..Default::default()
            };
            guest.send(binary("join_room", &join, 1)).await.unwrap();
            let asks: pb::JoinRequestPayload = answer(&mut host, "join_request")
                .await
                .decode_payload()
                .unwrap();
            let user_id = asks.user_id;
            let approve = pb::ApproveJoinPayload { user_id };
            host.send(binary("approve_join", &approve, 2))
                .await
                .unwrap();
            guests.push(guest);
        }
        hosts.push(host);
    }
    println!(
        "{ROOMS} rooms with four people: {:.1} MB",
        program.memory("VmRSS")
    );
    // Text that compression cannot shorten much, up to the limit of 100 KiB.
    let mut state = 0x9e37_79b9_7f4a_7c15_u64;
    let mut hex = || {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        format!("{state:016x}")
    };
    let mut queue = || {
        let songs = (0..395).map(|i| pb::TrackInfo {
            id: format!("s{i}"),
            title: (0..12).map(|_| hex()).collect(),
            ..Default::default()
        });
        let p = pb::PlaybackActionPayload {
            action: "sync_queue".into(),
            queue: songs.collect(),
            ..Default::default()
        };
        binary("playback_action", &p, 3)
    };
    let mut writers = Vec::new();
    let mut readers = Vec::new();
    for host in hosts {
        let (writer, mut reader) = host.split();
        // Two queues in turn, so that every one is a change that is sent and saved.
        writers.push((writer, [queue(), queue()]));
        readers.push(tokio::spawn(async move {
            while let Some(Ok(message)) = reader.next().await {
                if let Message::Close(frame) = message {
                    return format!("{frame:?}");
                }
            }
            "cut off".into()
        }));
    }
    let mut slowest = Duration::ZERO;
    let mut lost = 0;
    for round in 0..8 {
        for (writer, queues) in &mut writers {
            lost += usize::from(writer.send(queues[round % 2].clone()).await.is_err());
        }
        slowest = slowest.max(round_trip(&mut bystander).await);
        println!(
            "round {round}: {:.1} MB, database {:.1} MB, {lost} messages of hosts not sent",
            program.memory("VmRSS"),
            program.database()
        );
        sleep(Duration::from_millis(1400)).await;
    }
    for reader in readers.into_iter().filter(|r| r.is_finished()).take(3) {
        println!("a host: {}", reader.await.unwrap());
    }
    let sockets = std::fs::read_to_string("/proc/net/sockstat").unwrap();
    println!(
        "{}",
        sockets.lines().find(|l| l.starts_with("TCP")).unwrap()
    );
    println!(
        "at most {:.1} MB, database {:.1} MB, slowest answer to somebody else {slowest:?}",
        program.memory("VmHWM"),
        program.database()
    );
    assert_eq!(lost, 0);
    assert!(program.memory("VmHWM") < 200.0);
    program.finish().await;
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
#[ignore = "a measurement for Linux"]
async fn ten_thousand_half_open_connections() {
    let program = Program::start().await;
    let mut inside = program.connect(1).await;
    let mut slowest = round_trip(&mut inside).await;
    let mut held = Vec::new();
    let began = Instant::now();
    for i in 0..10_000 {
        let mut stream = TcpStream::connect(("127.0.0.1", program.port))
            .await
            .unwrap();
        let _ = stream.write_all(b"GET /ws HTTP/1.1\r\nHost: x\r\n").await;
        held.push(stream);
        if i % 1000 == 0 {
            slowest = slowest.max(round_trip(&mut inside).await);
        }
    }
    println!(
        "10,000 half-open connections in {:?}: {:.1} MB, slowest answer to somebody inside {slowest:?}",
        began.elapsed(),
        program.memory("VmHWM")
    );
    let mut open = 0;
    for stream in &mut held {
        let read = stream.read_u8();
        open += usize::from(
            tokio::time::timeout(Duration::from_micros(500), read)
                .await
                .is_err(),
        );
    }
    println!("{open} of them are still held");
    assert!(open <= 500);
    // A newcomer gets in while the strangers still hold on, as soon as their ten seconds are over.
    let mut newcomer = loop {
        let mut request = format!("ws://127.0.0.1:{}/ws", program.port)
            .into_client_request()
            .unwrap();
        request
            .headers_mut()
            .insert("cf-connecting-ip", "10.9.9.9".parse().unwrap());
        let stream = TcpStream::connect(("127.0.0.1", program.port))
            .await
            .unwrap();
        if let Ok((socket, _)) = client_async(request, stream).await {
            break socket;
        }
        sleep(Duration::from_millis(200)).await;
    };
    round_trip(&mut newcomer).await;
    println!("a newcomer is inside after {:?}", began.elapsed());
    assert!(began.elapsed() < Duration::from_secs(20));
    program.finish().await;
}

/// 1,400 connections, each with an address of its own, send without a break: messages that are
/// expensive to unpack, small ones and pongs. Somebody else must still be served, and what the
/// server does not read must not pile up.
#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
#[ignore = "a measurement for Linux"]
async fn everybody_sends_without_a_break() {
    let program = Arc::new(Program::start().await);
    let mut packed = GzEncoder::new(Vec::new(), Compression::best());
    std::io::Write::write_all(&mut packed, &[0; 30_000]).unwrap();
    let expensive = pb::Envelope {
        r#type: "ping".into(),
        payload: packed.finish().unwrap().into(),
        compressed: true,
        request_id: 1,
    };
    let expensive = Message::Binary(expensive.encode_to_vec().into());
    let mut sockets = Vec::new();
    for number in 0..1_400 {
        sockets.push(program.connect(1_000 + number).await);
    }
    let mut senders = Vec::new();
    for mut socket in sockets {
        let expensive = expensive.clone();
        senders.push(tokio::spawn(async move {
            loop {
                for frame in [
                    expensive.clone(),
                    Message::Pong("x".into()),
                    Message::Binary(vec![7; 1024].into()),
                ] {
                    if socket.send(frame).await.is_err() {
                        return;
                    }
                }
            }
        }));
    }
    let used = || {
        let stat = std::fs::read_to_string(format!("/proc/{}/stat", program.child.id())).unwrap();
        let after_name = stat.rsplit(") ").next().unwrap().split(' ');
        let ticks = after_name.skip(11).take(2);
        ticks.map(|t| t.parse::<f64>().unwrap()).sum::<f64>() / 100.0
    };
    let (began, before) = (Instant::now(), used());
    // In a thread of its own, so that only the server's time is measured.
    let asked = program.clone();
    let bystander = std::thread::spawn(move || {
        let alone = tokio::runtime::Builder::new_current_thread();
        let alone = { alone }.enable_all().build().unwrap();
        alone.block_on(async {
            let mut bystander = asked.connect(1).await;
            let mut trips = Vec::new();
            while began.elapsed() < Duration::from_secs(10) {
                trips.push(round_trip(&mut bystander).await);
                sleep(Duration::from_millis(100)).await;
            }
            trips
        })
    });
    let mut trips = tokio::task::spawn_blocking(|| bystander.join().unwrap())
        .await
        .unwrap();
    trips.sort();
    let sockets = std::fs::read_to_string("/proc/net/sockstat").unwrap();
    println!(
        "{:.1} processors, at most {:.1} MB, answers to somebody else {:?}, the slowest {:?}, {} senders left\n{}",
        (used() - before) / began.elapsed().as_secs_f64(),
        program.memory("VmHWM"),
        trips[trips.len() / 2],
        trips[trips.len() - 1],
        senders.iter().filter(|s| !s.is_finished()).count(),
        sockets.lines().find(|l| l.starts_with("TCP")).unwrap()
    );
    assert!(trips[trips.len() - 1] < Duration::from_secs(3));
    assert!(program.memory("VmHWM") < 200.0);
    for sender in senders {
        sender.abort();
    }
}
