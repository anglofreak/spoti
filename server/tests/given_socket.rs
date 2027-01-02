// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

//! The program itself with a socket that somebody else has opened, as systemd does it.
#![cfg(unix)]

mod common;
use futures_util::SinkExt;
use metroserver::{store::Store, wire::pb};
use std::{
    io::{Read, Write},
    net::{SocketAddr, TcpListener, TcpStream},
    os::fd::OwnedFd,
    path::{Path, PathBuf},
    process::{Child, Command, Stdio},
    thread::sleep,
    time::Duration,
};

/// The variable names the program where the tests run on another computer than the one that built them.
fn program() -> String {
    std::env::var("CARGO_BIN_EXE_metroserver")
        .unwrap_or_else(|_| env!("CARGO_BIN_EXE_metroserver").into())
}

fn health(address: SocketAddr) -> std::io::Result<String> {
    let mut stream = TcpStream::connect(address)?;
    stream.set_read_timeout(Some(Duration::from_secs(5)))?;
    stream.write_all(b"GET /health HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")?;
    let mut answer = String::new();
    stream.read_to_string(&mut answer)?;
    Ok(answer)
}

/// Starts the program with this socket, as systemd does: from descriptor 3 on, with the name of the
/// process that it is for. `around` is a command that starts it in turn.
fn start(given: TcpListener, around: &str, folder: &Path, own_port: u16) -> Child {
    std::fs::create_dir_all(folder).unwrap();
    let command = format!("LISTEN_PID=$$ exec {around} \"$0\" 3<&0 </dev/null");
    Command::new("sh")
        .args(["-c", &command])
        .arg(program())
        .env("LISTEN_FDS", "1")
        .env("PORT", own_port.to_string())
        .env("DATABASE_FILE", folder.join("rooms.db"))
        .stdin(Stdio::from(OwnedFd::from(given)))
        .stdout(Stdio::null())
        .spawn()
        .unwrap()
}
fn folder(name: &str) -> PathBuf {
    std::env::temp_dir().join(format!("{name}-{}", std::process::id()))
}

/// With a container that has no network, the tunnel must still count as a neighbour on this
/// computer. Otherwise all listeners would share the limits of one address.
#[test]
#[ignore = "needs Linux and the right to make a network namespace: unshare -n"]
fn without_a_network_of_its_own_the_program_still_trusts_the_tunnel() {
    let given = TcpListener::bind("127.0.0.1:0").unwrap();
    let address = given.local_addr().unwrap();
    let folder = folder("no-network");
    let mut child = start(given, "unshare -n", &folder, 8080);
    let ours = std::fs::read_link("/proc/self/ns/net").unwrap();
    assert!(health(address).unwrap().starts_with("HTTP/1.1 200"));
    let network = std::fs::read_link(format!("/proc/{}/ns/net", child.id())).unwrap();
    assert_ne!(network, ours);
    // 32 connections are allowed for one address, so the 33rd only comes in with one of its own.
    let connect = |forwarded: String| {
        let mut stream = TcpStream::connect(address).unwrap();
        let request = format!(
            "GET /ws HTTP/1.1\r\nHost: x\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\
             Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: MDEyMzQ1Njc4OWFiY2RlZg==\r\n\
             CF-Connecting-IP: {forwarded}\r\n\r\n"
        );
        stream.write_all(request.as_bytes()).unwrap();
        let mut status = [0; 12];
        stream.read_exact(&mut status).unwrap();
        (stream, String::from_utf8_lossy(&status[9..]).into_owned())
    };
    let many: Vec<_> = (0..40).map(|i| connect(format!("10.0.0.{i}"))).collect();
    let one: Vec<_> = (0..40).map(|_| connect("10.0.1.1".into())).collect();
    child.kill().unwrap();
    child.wait().unwrap();
    std::fs::remove_dir_all(&folder).unwrap();
    assert!(many.iter().all(|(_, status)| status == "101"));
    assert_eq!(one.iter().filter(|(_, status)| status == "429").count(), 8);
}

#[test]
fn the_program_serves_a_socket_that_it_was_given_and_opens_none() {
    let given = TcpListener::bind("127.0.0.1:0").unwrap();
    let address = given.local_addr().unwrap();
    // A port that is free now, which the program would open if it did not see the socket.
    let free = TcpListener::bind("127.0.0.1:0").unwrap();
    let own = free.local_addr().unwrap();
    drop(free);
    let folder = folder("given-socket");
    let mut child = start(given, "", &folder, own.port());
    // The system already holds the connection while the program starts.
    let answer = health(address).unwrap();
    assert!(answer.starts_with("HTTP/1.1 200"), "{answer}");
    assert!(TcpStream::connect(own).is_err());
    #[cfg(target_os = "linux")]
    {
        // Every thread has given up opening connections and starting programs (src/confine.rs).
        let threads = std::fs::read_dir(format!("/proc/{}/task", child.id())).unwrap();
        let mut seen = 0;
        for thread in threads {
            let status = std::fs::read_to_string(thread.unwrap().path().join("status")).unwrap();
            for line in ["NoNewPrivs:\t1\n", "Seccomp:\t2\n"] {
                assert!(status.contains(line), "{status}");
            }
            seen += 1;
        }
        assert!(seen > 1);
        // The memory with names and tokens is written nowhere, whatever happens: the kernel gives
        // the files of such a process to root.
        use std::os::unix::fs::MetadataExt;
        let owner = |id: u32| std::fs::metadata(format!("/proc/{id}/maps")).unwrap().uid();
        if owner(std::process::id()) != 0 {
            assert_eq!(owner(child.id()), 0);
        }
    }
    let stop = Command::new("sh")
        .args(["-c", &format!("kill -TERM {}", child.id())])
        .status();
    assert!(stop.unwrap().success());
    let mut ended = None;
    for _ in 0..100 {
        ended = child.try_wait().unwrap();
        if ended.is_some() {
            break;
        }
        sleep(Duration::from_millis(100));
    }
    if ended.is_none() {
        child.kill().unwrap();
    }
    std::fs::remove_dir_all(&folder).unwrap();
    assert!(ended.is_some_and(|status| status.success()), "{ended:?}");
}

/// Somebody who does not answer the goodbye is waited for. A computer that shuts down does not
/// always have that second, and a room that was made just before must not be lost.
#[tokio::test]
async fn the_rooms_are_saved_before_people_are_waited_for() {
    let given = TcpListener::bind("127.0.0.1:0").unwrap();
    let address = given.local_addr().unwrap();
    let folder = folder("saved-first");
    let mut child = start(given, "", &folder, 8080);
    let stream = tokio::net::TcpStream::connect(address).await.unwrap();
    let url = format!("ws://{address}/ws");
    let mut host = tokio_tungstenite::client_async(url, stream)
        .await
        .unwrap()
        .0;
    let username = "Host".into();
    let create = common::binary(
        "create_room",
        &pb::CreateRoomPayload {
            username,
            ..Default::default()
        },
        1,
    );
    host.send(create).await.unwrap();
    let made = common::next_message(&mut host).await;
    assert_eq!(made.msg_type, "room_created");
    // From here on the host reads nothing.
    let stop = format!("kill -TERM {0}; sleep 0.4; kill -KILL {0}", child.id());
    let _ = Command::new("sh").args(["-c", &stop]).status();
    let ended = child.wait().unwrap();
    let rooms = Store::open(&folder.join("rooms.db")).unwrap().load();
    std::fs::remove_dir_all(&folder).unwrap();
    assert!(!ended.success(), "it did not wait for the host");
    assert_eq!(rooms.unwrap().rooms.len(), 1);
}
