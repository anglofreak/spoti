# Listen together: the server

A small WebSocket server for rooms in which people hear the same music at the same time. The server passes on what plays, where, and what comes next. The host's app can share the file that it plays, which then waits in memory until the guests have fetched it, so that everyone hears the same recording; otherwise everyone plays the songs from their own sources. The server writes no sound to a disk, needs no account and knows nothing about the services behind the songs.

It is [metroserver](https://github.com/MetrolistGroup/metroserver) by the Metrolist project with the changes that [CHANGES.md](CHANGES.md) lists.

| | |
| --- | --- |
| [PROTOCOL.md](PROTOCOL.md) | Everything an app needs to know |
| `proto/` | The messages |
| `fixtures/` | Examples as JSON and bytes, used as tests by the server and the apps |
| `simulator/` | Hosts, guests, many rooms, a check and attacks, see [simulator/README.md](simulator/README.md) |
| `src/`, `tests/` | The server |
| `deploy/` | Files for running it in a container behind a tunnel, see [below](#in-a-container-behind-a-tunnel) |

## Build, test, run

Needed: Rust 1.100.1 (`rustup` takes the version from `rust-toolchain.toml`) and `protoc`, the compiler for protobuf. The simulator needs Node 22.2 or later (tried with 26) and no packages.

```sh
cargo test --locked
cargo build --release --locked
PORT=7780 target/release/metroserver          # Linux
$env:PORT = 7780; target\release\metroserver  # Windows, PowerShell
curl http://127.0.0.1:7780/health             # {"status":"ok"}
```

**Without anything system-wide**, for example on Windows without administrator rights:

1. Choose a folder and set `RUSTUP_HOME` and `CARGO_HOME` to two folders in it. Run `rustup-init --no-modify-path --default-toolchain 1.100.1-x86_64-pc-windows-gnullvm`. This toolchain needs no Visual Studio.
2. Unpack [llvm-mingw](https://github.com/mstorsjo/llvm-mingw/releases) (`ucrt-x86_64`), which has the linker, and [protoc](https://github.com/protocolbuffers/protobuf/releases). Put the `bin` folder of llvm-mingw and that of cargo first in `PATH`, and set `PROTOC` to the path of `protoc`.
3. Set `RUSTUP_TOOLCHAIN` to the name of the toolchain, and build. Deleting the folder removes everything.

On Linux the first step with the ordinary toolchain is enough if a C compiler is there. `cargo build --target x86_64-unknown-linux-musl` makes a program that runs on every Linux, also when it is built on Windows with `CARGO_TARGET_X86_64_UNKNOWN_LINUX_MUSL_LINKER=rust-lld`.

Some tests need Linux and more rights or time and are started by name:

```sh
ulimit -n 32768
cargo test --release --test worst_case -- --ignored --nocapture --test-threads 1
cargo test --test given_socket -- --include-ignored    # as root, for a network namespace of its own
```

## Settings

All of them are environment variables.

| | Default | |
| --- | --- | --- |
| `PORT` | 8080 | Not used when systemd hands over a socket (`LISTEN_FDS`) |
| `DATABASE_FILE` | `metroserver.db` | Rooms, queues and seats, so that a restart ends no room. Saved every 2 s and at the end. |
| `TRUSTED_PROXY_CIDRS` | `127.0.0.0/8,::1/128` | Who may name the address of a client in `CF-Connecting-IP` |
| `MIN_PROTOCOL` | 0 | The oldest `protocol` that an app may have. 1 refuses apps that do not name one. |
| `UA_POLICY_FILE` | – | Kinds of apps to refuse, see `ua_policy.example.json`. `SIGHUP` reads it again. |
| `RUST_LOG` | `info` | Starts and errors, as JSON on standard output. Names, codes, tokens and addresses are never logged. |

The limits are in `src/config.rs` and described in [PROTOCOL.md](PROTOCOL.md#8-limits).

**What is stored:** for each room its code, the names that people chose, the tokens of their seats, the queue and the settings. Addresses are never stored. A room is deleted when it ends, 15 minutes after the last person has left, or after 12 hours in which nobody did anything.

**What it needs:** measured with four people and 200 songs in every room, a change every five seconds.

| Rooms | People | Memory on Linux | On Windows | Processor, of one core |
| --- | --- | --- | --- | --- |
| 0 | 0 | 3 MB | 8 MB | 0 % |
| 10 | 40 | 5 MB | 12 MB | 0.2 % |
| 100 | 400 | 20 MB | 27 MB | 1.4 % |
| 300, the limit | 1,200 | 53 MB, database 4 MB | 60 MB | 3.7 % |
| 1 with 100 people | 100 | | 12 MB | 0.1 % |

A room in which four people listen for an hour takes 0.4 s of processor time, and the memory does not grow.

Loads that strangers can make, on Linux, as the kernel counts them for a container:

| | Program | With the database in memory and the buffers of the connections |
| --- | --- | --- |
| 299 rooms with the largest queue in which nobody but the hosts reads | 180 MB | 250 MB |
| 1,400 connections that send without a break | 39 MB | 90 MB; somebody else gets an answer within 0.6 s |
| 10,000 half-open connections | 14 MB | 16 MB |

With up to 320 MB for shared sound the container therefore gets 1 GB. What gives way first is the processor (one core), then the connection to the internet; the memory stays below its limit.

## In a container behind a tunnel

`deploy/` holds an example for a computer with systemd 254 or later and Podman 5 or later, whose only way to the internet is a tunnel program such as `cloudflared` on the same computer. It runs like this on one Fedora computer since 2026-12-30; [what is tested](#what-is-tested-and-what-is-not) says what has been tried.

systemd opens the port on 127.0.0.1 and hands it to the container. The container has no network, no writable file except the folder of the database, no rights, and no other program inside. The connections that systemd hands over still belong to the network of the computer, and a program that somebody has taken over could turn one into a connection to another service on 127.0.0.1. The server therefore asks the kernel to refuse that to itself as soon as it listens (`src/confine.rs`). The database lies in `%t`, which is memory: nothing is written to a disk, a restart of the program keeps the rooms, and a restart of the computer ends them.

```sh
podman build --tag localhost/together --file deploy/Containerfile .
mkdir -p ~/.config/systemd/user ~/.config/containers/systemd
cp deploy/together.socket deploy/together-health.* ~/.config/systemd/user/
cp deploy/together.container ~/.config/containers/systemd/
# Choose a free port, the same in together.socket and together-health.service.
systemctl --user daemon-reload
systemctl --user enable --now together.socket together-health.timer
curl http://127.0.0.1:7780/health
loginctl enable-linger    # so that it runs without anybody being logged in
```

Then the rule for the tunnel, `deploy/tunnel.example.yml`, and the file that the apps read, `deploy/together.json`, on the website.

**Check before it is opened to anybody:**

1. `node simulator/tunnel.mjs ws://127.0.0.1:7780/ws` says that the forwarded address is believed. Otherwise all people count as one address, and the 33rd is refused.
2. `node simulator/tunnel.mjs wss://together.example.org/ws` says that it is **not** believed when it comes from outside, because the tunnel replaces it. Otherwise people could choose their address, and the limits would count for nobody. Cloudflare answers such a connection itself with HTTP 403, which the program reports as not believed too.
3. The first line of `journalctl --user -u together` says `Server listening` with the address `127.0.0.1:7780`. Another address, such as `[::]:8080`, means that the socket was not handed over.
4. `grep Seccomp_filters /proc/$(podman inspect together --format '{{.State.Pid}}')/status` says 2 or more: one filter is Podman's, the other the server's own. The log has no line `The system does not limit what this program may ask for`.
5. `podman stats --no-stream together` names 1 GB as the limit. A computer that does not hand `memory` over to its users would ignore it and name all of its memory.
6. `podman kill --signal KILL together` while somebody is in a room: the server is back within seconds and the room goes on.
7. `podman exec` finds no shell, and `podman inspect together --format '{{.HostConfig.NetworkMode}} {{.HostConfig.ReadonlyRootfs}} {{.EffectiveCaps}}'` says `none true []`.
8. `https://together.example.org/sound/x/0` answers 404 with the text `no such sound`. Without that text it is the tunnel that answers, and no sound gets through.

**Why the tunnel counts as a neighbour:** the kernel notes the address of the other side when a connection arrives at the socket, and the socket stays in the network in which systemd opened it. Which process accepts the connection, and in which network that process lives, makes no difference. Podman's documentation describes the same for [`Network=none`](https://github.com/containers/podman/blob/main/docs/tutorials/socket_activation.md). A test shows it on Linux with a network namespace of its own (`tests/given_socket.rs`).

**Stop at once**, in this order from soft to hard:

| | |
| --- | --- |
| `"on": false` in `together.json` | The apps no longer offer it. Rooms that exist go on. |
| `systemctl --user stop together-health.timer together.socket together.service` | Everybody is disconnected now, and nothing starts it again until the next login or boot. |
| `systemctl --user disable together-health.timer together.socket` as well | It stays off. |
| `rm -r $XDG_RUNTIME_DIR/together` (`podman unshare rm -r …`) | Forgets all rooms |

**Update:** build the image again and `systemctl --user restart together.service`. The apps come back by themselves within a few seconds, and the rooms survive. To go back, keep the old image under a second name first: `podman tag localhost/together localhost/together:before`.

**Health:** `together-health.timer` asks `/health` once a minute and restarts the server when it does not answer four times in a row, for 30 to 70 seconds. It leaves a server alone that was stopped by hand.

**Restarting the tunnel:** `cloudflared` waits up to 30 seconds for open connections before it ends, and a room keeps one open for as long as it lasts. A planned restart therefore takes everything behind the same tunnel away for about half a minute. The rooms survive it.

**Source code:** whoever runs the server for others has to offer them the source of exactly this version (section 13 of the GNU AGPL). Publish it before the first room, and link to it where people read about Listen together.

## What is tested and what is not

| | |
| --- | --- |
| Windows and Linux (kernel 5.15) | All tests, among them the examples, all limits and random bytes |
| Linux | A socket handed over as systemd does it, also without a network of its own; what the program gives up by itself; the three loads above |
| Every order in PROTOCOL.md | `simulator/check.mjs`, 179 comparisons |
| Fedora with Podman, systemd and a Cloudflare tunnel | The first seven checks above, `check.mjs` against the running container, and two rooms over the internet: tunnel ended (everybody back after 5 s) and server killed (after 2 s), and the song went on. The server used 1.6 MB of memory. |

## Licence

metroserver is under the GPL, version 3 ([LICENSE](LICENSE)), and so are the files that come from it. New files name the GNU AGPL, version 3, in their first lines. Section 13 of both licences allows combining them. [CHANGES.md](CHANGES.md) says which file is which.
