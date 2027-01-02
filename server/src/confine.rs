// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

//! What the program gives up as soon as it no longer needs it, so that an unknown fault in it can
//! do less.
//!
//! A socket belongs to the network in which it was opened, also when it is handed to a container
//! without a network, and so does every connection that arrives there. The system allows ending
//! such a connection and using the same socket to call another service of that network. The server
//! only ever answers, so it asks the system to refuse that and everything similar.

/// The system writes no picture of the memory to a disk when the program ends with a fault. It
/// would hold the names, codes and tokens of everybody. The memory can also not be read by other
/// programs of the same user.
pub fn keep_memory_private() {
    #[cfg(target_os = "linux")]
    // SAFETY: this only sets a property of the own process.
    if unsafe { libc::prctl(libc::PR_SET_DUMPABLE, 0, 0, 0, 0) } != 0 {
        let failure = std::io::Error::last_os_error();
        tracing::warn!(%failure, "A fault could write the memory to a disk");
    }
}

/// From now on, and for all threads: no new sockets or connections, no other programs. The
/// listening sockets must be open already.
pub fn only_answer() {
    #[cfg(all(
        target_os = "linux",
        any(target_arch = "x86_64", target_arch = "aarch64")
    ))]
    if let Err(failure) = filter::install(libc::SECCOMP_FILTER_FLAG_TSYNC) {
        tracing::warn!(%failure, "The system does not limit what this program may ask for");
    }
}

#[cfg(all(
    target_os = "linux",
    any(target_arch = "x86_64", target_arch = "aarch64")
))]
mod filter {
    use libc::*;
    use std::{io, mem::offset_of};

    #[cfg(target_arch = "x86_64")]
    const ARCHITECTURE: u32 = 0xc000_003e;
    #[cfg(target_arch = "aarch64")]
    const ARCHITECTURE: u32 = 0xc000_00b7;
    /// Calls from this number on belong to another way of counting them on x86-64.
    #[cfg(target_arch = "x86_64")]
    const OTHER_NUMBERS: u32 = 0x4000_0000;

    const REFUSED: [c_long; 27] = [
        // Another connection, also through a socket that is already open.
        SYS_socket,
        SYS_socketpair,
        SYS_connect,
        SYS_bind,
        SYS_listen,
        SYS_sendmsg,
        SYS_sendmmsg,
        // These could ask for all of it without any of the calls above.
        SYS_io_uring_setup,
        SYS_io_uring_enter,
        SYS_io_uring_register,
        // Another program, or the inside of one.
        SYS_execve,
        SYS_execveat,
        SYS_ptrace,
        SYS_process_vm_readv,
        SYS_process_vm_writev,
        SYS_pidfd_open,
        SYS_pidfd_getfd,
        // Parts of the system that a server has no use for.
        SYS_unshare,
        SYS_setns,
        SYS_mount,
        SYS_bpf,
        SYS_perf_event_open,
        SYS_userfaultfd,
        SYS_add_key,
        SYS_request_key,
        SYS_keyctl,
        SYS_open_by_handle_at,
    ];

    fn load(offset: usize) -> sock_filter {
        step(BPF_LD | BPF_W | BPF_ABS, offset as u32, 0, 0)
    }
    /// Skips `yes` steps if the comparison holds, otherwise `no`.
    fn step(code: u32, k: u32, yes: usize, no: usize) -> sock_filter {
        sock_filter {
            code: code as u16,
            jt: u8::try_from(yes).expect("a short way"),
            jf: u8::try_from(no).expect("a short way"),
            k,
        }
    }
    fn answer(k: u32) -> sock_filter {
        step(BPF_RET | BPF_K, k, 0, 0)
    }

    fn steps() -> Vec<sock_filter> {
        let equal = |k: u32, yes, no| step(BPF_JMP | BPF_JEQ | BPF_K, k, yes, no);
        let refuse = || answer(SECCOMP_RET_ERRNO | EPERM as u32);
        // The lower half of an argument stands first on both architectures.
        let argument =
            |n: usize, half: usize| load(offset_of!(seccomp_data, args) + 8 * n + 4 * half);
        let mut steps = vec![
            load(offset_of!(seccomp_data, arch)),
            equal(ARCHITECTURE, 1, 0),
            answer(SECCOMP_RET_KILL_PROCESS),
            load(offset_of!(seccomp_data, nr)),
        ];
        #[cfg(target_arch = "x86_64")]
        steps.extend([
            step(BPF_JMP | BPF_JGE | BPF_K, OTHER_NUMBERS, 0, 1),
            answer(SECCOMP_RET_KILL_PROCESS),
        ]);
        for call in REFUSED {
            steps.extend([equal(call as u32, 0, 1), refuse()]);
        }
        // `sendto` is how answers are written. It must not name an address or open a connection.
        steps.extend([
            equal(SYS_sendto as u32, 0, 7),
            argument(4, 0),
            equal(0, 0, 4),
            argument(4, 1),
            equal(0, 0, 2),
            argument(3, 0),
            step(BPF_JMP | BPF_JSET | BPF_K, MSG_FASTOPEN as u32, 0, 1),
            refuse(),
            answer(SECCOMP_RET_ALLOW),
        ]);
        steps
    }

    /// `SECCOMP_FILTER_FLAG_TSYNC` for all threads, 0 for this one alone.
    pub fn install(threads: c_ulong) -> io::Result<()> {
        let mut steps = steps();
        let program = sock_fprog {
            len: steps.len() as c_ushort,
            filter: steps.as_mut_ptr(),
        };
        // SAFETY: `program` points to `steps`, which lives until the kernel has copied it.
        let answer = unsafe {
            if prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0 {
                return Err(io::Error::last_os_error());
            }
            syscall(
                SYS_seccomp,
                SECCOMP_SET_MODE_FILTER,
                threads,
                &raw const program,
            )
        };
        match answer {
            0 => Ok(()),
            -1 => Err(io::Error::last_os_error()),
            thread => Err(io::Error::other(format!("thread {thread} does not follow"))),
        }
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        use std::{
            io::{Read, Write},
            net::{TcpListener, TcpStream},
            os::fd::AsRawFd,
            ptr::null,
        };

        fn refused(answer: impl TryInto<i64>) -> bool {
            answer.try_into().ok() == Some(-1)
                && io::Error::last_os_error().raw_os_error() == Some(EPERM)
        }

        /// Everything the server needs still works, and a connection that somebody has opened to it
        /// cannot be turned into one to another service of this computer.
        #[test]
        fn a_socket_that_was_handed_over_opens_no_other_connection() {
            let port = TcpListener::bind("127.0.0.1:0").unwrap();
            let address = port.local_addr().unwrap();
            // Without the filter it works: a connection of somebody else now leads to a service
            // that has nothing to do with it.
            let service = TcpListener::bind("127.0.0.1:0").unwrap();
            let _stranger = TcpStream::connect(address).unwrap();
            let (theirs, _) = port.accept().unwrap();
            // SAFETY: the addresses are complete and live until the calls return.
            unsafe {
                let mut to: sockaddr_in = std::mem::zeroed();
                let size = size_of::<sockaddr_in>() as socklen_t;
                assert_eq!(connect(theirs.as_raw_fd(), (&raw const to).cast(), size), 0);
                to.sin_family = AF_INET as sa_family_t;
                to.sin_port = service.local_addr().unwrap().port().to_be();
                to.sin_addr.s_addr = u32::from(std::net::Ipv4Addr::LOCALHOST).to_be();
                assert_eq!(connect(theirs.as_raw_fd(), (&raw const to).cast(), size), 0);
            }
            service.accept().unwrap();

            let mut people = [(); 2].map(|()| TcpStream::connect(address).unwrap());
            let (mut early, _) = port.accept().unwrap();
            // In a thread of its own, because it cannot be taken back.
            let limited = std::thread::spawn(move || {
                install(0).unwrap();
                let (mut late, _) = port.accept().unwrap();
                for stream in [&mut early, &mut late] {
                    let mut asked = [0; 4];
                    stream.read_exact(&mut asked).unwrap();
                    stream.write_all(&asked).unwrap();
                    stream.set_nodelay(true).unwrap();
                }
                std::fs::read_dir("/").unwrap();
                std::thread::spawn(|| ()).join().unwrap();

                // The way to another service: let go of the connection, then use the socket anew.
                let fd = early.as_raw_fd();
                // SAFETY: plain system calls with valid pointers, or with none at all.
                unsafe {
                    let mut nowhere: sockaddr = std::mem::zeroed();
                    nowhere.sa_family = AF_UNSPEC as sa_family_t;
                    let size = size_of::<sockaddr>() as socklen_t;
                    assert!(refused(connect(fd, &raw const nowhere, size)));
                    let (text, to) = (b"x".as_ptr().cast(), &raw const nowhere);
                    assert!(refused(sendto(fd, text, 1, 0, to, size)));
                    assert!(refused(sendto(fd, text, 1, MSG_FASTOPEN, null(), 0)));
                    let message: msghdr = std::mem::zeroed();
                    assert!(refused(sendmsg(fd, &raw const message, 0)));
                    assert!(refused(listen(fd, 1)));
                    assert!(refused(syscall(SYS_io_uring_setup, 1, null::<u8>())));
                    let nothing = null::<c_char>();
                    assert!(refused(execve(
                        c"/bin/sh".as_ptr(),
                        &raw const nothing,
                        null()
                    )));
                }
                for failure in [
                    TcpListener::bind("127.0.0.1:0").unwrap_err(),
                    TcpStream::connect(address).unwrap_err(),
                ] {
                    assert_eq!(failure.raw_os_error(), Some(EPERM));
                }
                early.write_all(b"end").unwrap();
            });
            for person in &mut people {
                person.write_all(b"ping").unwrap();
                let mut answer = [0; 4];
                person.read_exact(&mut answer).unwrap();
                assert_eq!(&answer, b"ping");
            }
            limited.join().unwrap();
            let mut end = String::new();
            people[0].read_to_string(&mut end).unwrap();
            assert_eq!(end, "end");
        }
    }
}
