// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

//! The sockets on which the server listens: its own port, or sockets that systemd has opened and
//! hands over. With those the server needs no network of its own.

use std::{
    io,
    net::{Ipv4Addr, Ipv6Addr, SocketAddr},
};
use tokio::net::{TcpListener, TcpSocket};

/// Without these, the system keeps megabytes for every client that does not read, and for every
/// one that sends faster than the server reads. All connections of the computer share that memory,
/// and they stand still when it is used up. Linux doubles the values. A socket of systemd takes
/// them from `SendBuffer=` and `ReceiveBuffer=`.
const SEND_BUFFER: u32 = 16 * 1024;
const RECEIVE_BUFFER: u32 = 32 * 1024;

pub fn listeners(port: u16) -> io::Result<Vec<TcpListener>> {
    #[cfg(unix)]
    if let Some(sockets) = handed_over()? {
        return Ok(sockets);
    }
    own(port)
}

fn bind(address: SocketAddr) -> io::Result<TcpListener> {
    let socket = if address.is_ipv6() {
        TcpSocket::new_v6()?
    } else {
        TcpSocket::new_v4()?
    };
    // Lets a new start take the port at once, as tokio does it by itself. Windows would let two
    // programs share the port.
    #[cfg(unix)]
    socket.set_reuseaddr(true)?;
    // Every accepted connection inherits them.
    socket.set_send_buffer_size(SEND_BUFFER)?;
    socket.set_recv_buffer_size(RECEIVE_BUFFER)?;
    socket.bind(address)?;
    socket.listen(1024)
}

fn own(port: u16) -> io::Result<Vec<TcpListener>> {
    let ipv4 = |port| bind((Ipv4Addr::UNSPECIFIED, port).into());
    let Ok(ipv6) = bind((Ipv6Addr::UNSPECIFIED, port).into()) else {
        return Ok(vec![ipv4(port)?]);
    };
    let port = ipv6.local_addr()?.port();
    // Bind IPv4 separately when the system's IPv6 listener is not dual stack.
    match ipv4(port) {
        Ok(ipv4) => Ok(vec![ipv6, ipv4]),
        Err(failure) if failure.kind() == io::ErrorKind::AddrInUse => Ok(vec![ipv6]),
        Err(failure) => Err(failure),
    }
}

/// How many sockets `LISTEN_FDS` announces to this process (sd_listen_fds(3)).
#[cfg(any(unix, test))]
fn announced(fds: Option<&str>, pid: Option<&str>, own_pid: u32) -> io::Result<i32> {
    let Some(fds) = fds else { return Ok(0) };
    // The variables can be left over from a parent process, for which the sockets were meant.
    if pid.is_some_and(|pid| pid.parse() != Ok(own_pid)) {
        return Ok(0);
    }
    fds.parse()
        .ok()
        .filter(|count| (1..=16).contains(count))
        .ok_or_else(|| io::Error::other("LISTEN_FDS is not a usable number of sockets"))
}

#[cfg(unix)]
fn handed_over() -> io::Result<Option<Vec<TcpListener>>> {
    use std::os::fd::{FromRawFd, OwnedFd};
    /// The first descriptor that systemd passes.
    const FIRST: i32 = 3;
    let variable = |name: &str| std::env::var(name).ok();
    let count = announced(
        variable("LISTEN_FDS").as_deref(),
        variable("LISTEN_PID").as_deref(),
        std::process::id(),
    )?;
    if count == 0 {
        return Ok(None);
    }
    (FIRST..FIRST + count)
        .map(|fd| {
            // SAFETY: the variables say that these descriptors are open and meant for this
            // process, and this function runs once, before anything else opens or closes them.
            let socket = std::net::TcpListener::from(unsafe { OwnedFd::from_raw_fd(fd) });
            // Fails for a socket that is not TCP over IPv4 or IPv6.
            socket.local_addr()?;
            socket.set_nonblocking(true)?;
            TcpListener::from_std(socket)
        })
        .collect::<io::Result<_>>()
        .map(Some)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn listener_accepts_ipv4_and_ipv6_localhost() {
        let listeners = own(0).unwrap();
        let port = listeners[0].local_addr().unwrap().port();
        tokio::net::TcpStream::connect(("127.0.0.1", port))
            .await
            .unwrap();
        if listeners[0].local_addr().unwrap().is_ipv6() {
            tokio::net::TcpStream::connect(("::1", port)).await.unwrap();
        }
    }

    #[tokio::test]
    async fn an_accepted_connection_keeps_little_for_both_sides() {
        let listener = bind((Ipv4Addr::LOCALHOST, 0).into()).unwrap();
        let address = listener.local_addr().unwrap();
        let _client = tokio::net::TcpStream::connect(address).await.unwrap();
        let accepted = listener.accept().await.unwrap().0.into_std().unwrap();
        let accepted = TcpSocket::from_std_stream(accepted);
        assert!(accepted.send_buffer_size().unwrap() <= 2 * SEND_BUFFER);
        assert!(accepted.recv_buffer_size().unwrap() <= 2 * RECEIVE_BUFFER);
    }

    #[test]
    fn only_sockets_meant_for_this_process_are_taken() {
        for (fds, pid, expected) in [
            (None, None, Some(0)),
            (Some("1"), Some("7"), Some(1)),
            (Some("2"), None, Some(2)),
            (Some("1"), Some("8"), Some(0)),
            (Some("1"), Some("x"), Some(0)),
            (Some("0"), Some("7"), None),
            (Some("-1"), Some("7"), None),
            (Some("x"), Some("7"), None),
        ] {
            assert_eq!(announced(fds, pid, 7).ok(), expected, "{fds:?} {pid:?}");
        }
    }
}
