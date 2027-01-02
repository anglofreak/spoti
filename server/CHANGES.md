# What differs from metroserver

This folder began on 30 December 2026 as a copy of [metroserver](https://github.com/MetrolistGroup/metroserver), commit `b9d0d5a933`, with its tests, GPL-3.0. In that state 102 tests passed on Windows. All later changes were made by the Spoti project and are listed here, each with its reason. Apps of Metrolist can still use this server: field numbers, types and codes are theirs, and everything new is an addition.

## Files

| From metroserver, changed | New |
| --- | --- |
| `src/` except the files on the right, `tests/{common/mod,lifecycle,protocol,rooms,server,store}.rs`, `proto/listentogether.proto`, `build.rs`, `Cargo.toml`, `Cargo.lock`, `ua_policy.example.json` | `src/{confine,fairness,guests,limits,signals,sockets}.rs`, `tests/{additions,fixtures,limits,given_socket,stability,worst_case}.rs`, `PROTOCOL.md`, `fixtures/`, `simulator/`, `deploy/` |

`LICENSE` and `rust-toolchain.toml` are unchanged. Not taken over: `Dockerfile`, `.dockerignore`, `.github/`, `docs/metrolist-integration.md` and the submodule `metroproto`, whose schema is now `proto/`.

## Left out

| What | Why |
| --- | --- |
| The rules "advert" and "rickroll", which changed the queue of some apps | No room here is changed for the kind of app somebody uses |
| Counting the connections of each app version, `/uas`, `UA_ADMIN_TOKEN`, the crate `subtle` | Nothing about people is stored that the rooms do not need |

## Additions to the messages

Numbers from 100 on; described in PROTOCOL.md.

| Addition | Why |
| --- | --- |
| `isrc`, `explicit` | The same recording is found on another service |
| `RoomSettings`, `room_settings` | "Guests can control", "Accept everyone" |
| `guest_action` | Guests use the player's buttons. The server passes the press to the host, whose app stays the only one that changes the room. |
| `placed` in `approve_suggestion` | The host's app sorts the song in by itself |
| `end_for_all` | "End room". Without it, leaving hands the room to somebody else, as before. |
| `code` in `kicked` and `join_rejected` | The apps have 21 languages and cannot show the English reason |
| `retry_after_ms` in `error` | "Try again later" with a time |
| `added_by` | Two people can have the same name. Only this shows who may take the song out again. |
| `owner_id`, `temporary` | The apps show that the host is only away |
| `removed_before` | "Accept everyone" must not let somebody in again whom the host has removed |
| `protocol`, `guest_only`, `MIN_PROTOCOL` | A later version can ask old apps to update; a television never becomes host |

## Behaviour

| Change | Why |
| --- | --- |
| Pages from `https://xpui.app.spotify.com` may connect | Spotify's desktop client sends this origin |
| Ten wrong room codes from one address in ten minutes, then no code is accepted | Guessing |
| An IPv6 address counts by its first 64 bits | One home has all addresses below them |
| Names and texts lose control characters, direction marks and invisible characters; names have at most 30 characters (50 bytes) | A name could otherwise look like another one or turn the text around it |
| Pictures only from `https://i.scdn.co/image/…` | The address of a picture is opened by every guest. A host could learn their addresses with one of their own. |
| 300 rooms and 1,500 connections (10,000 each), 500 connections before the upgrade; 20 rooms from one address at the same time | Little memory, and nobody should take all rooms |
| Host 128 KiB for each message, everybody else 16 KiB (512 KiB); 256 and 32 KiB unpacked (2 MiB). Also counted while a message is unfinished. | A stranger could hold 512 KiB with each connection |
| 512 KiB at once and 64 KiB a second for each connection | 60 messages a second could be 30 MiB |
| Queue 100 KiB (200 KiB) | 300 rooms have to fit into little memory. 200 songs need 43 KB. |
| Unread messages: 1 MiB for one client (8 MiB) and 512 messages (256), 16 MiB for all together, small send buffers in the system | People who do not read |
| 40 requests to join a minute from an address; 60 suggestions a minute and 10 presses in 5 s from a guest; no more of them while 256 messages wait for the host (`host_busy`) | Guests could fill the host's queue of messages, which ended the host's connection and gave the room to one of them |
| 20 returns a minute to one seat | Each one sends the whole room |
| A full state once in 5 s (1 s) | The same |
| Request headers 16 KiB and 10 s (64 KiB, 60 s) | Connections that never finish their request |
| A room in which nobody did anything for 12 hours ends. Pings do not count. | One connection could keep a room for ever |
| A temporary host cannot hand the room over, end it, change its settings or remove its owner | The owner only lost the connection for a moment |
| The older connection of a seat is closed with 4001 | With an ordinary end the two would replace each other again and again |
| Several rooms are saved in one transaction, but at most 32 | The database kept the old and new version of all rooms at the same time |
| The queue that the database has is remembered without keeping its songs | Memory |
| A saved room that cannot be read is left out. Before, the server did not start. | One damaged room would have ended all of them |
| The log does not name the code of a damaged room | The code opens the room |
| A socket from systemd (`LISTEN_FDS`) | The container needs no network |
| It builds and runs on Windows. Rights of the database file and `SIGHUP` stay as they were on Unix. | The apps are developed there |
| Joining takes the locks in the same order as everything else | Joining, saving and making a room at the same moment could wait for each other for ever, and the whole server with them |
| Every request to join and every new room gets a new `user_id` | Somebody who was declined kept theirs, and apps do not ask twice about an id that they know. It also showed that two people in two rooms are the same one. |
| Changes that send the whole queue: 2 MiB for each person at once, then 64 KiB a second | A message of 60 bytes sent 100 KB to everybody, 60 times a second |
| When all rooms or connections are taken, somebody with many addresses gives one up for a newcomer; so does a room in which its host has waited alone for 10 minutes | The limits count single addresses, and an IPv6 network has thousands |
| Beyond 16 MiB of unread messages, those who hold the most are cut off first | Strangers who do not read could cut off a host who had just come back |
| 600 frames or 1 MiB in a second, then a connection is not read until the second is over; everybody else has a turn after each message | Pings, pongs and texts had no limit, and 1,400 connections that never stop let the others wait for 9 seconds (now half a second) |
| Only the pong that answers the last ping counts for the distance | Somebody could look close with pongs that nobody had asked for, and the closest person leads when the host is away |
| A damaged database is replaced by an empty one | The program ended at each start, for ever |
| Rooms are saved before people are told about the restart, and again at the end | Whoever ended the program meanwhile lost the last two seconds |
| `/health` answers 503 when the rooms stand still | It said "ok" as long as the program ran |
| Two `CF-Connecting-IP` in one request count as none | Which one the tunnel wrote is not known |
| Errors about a damaged record do not quote it | A name could have come into the log |
| On Linux the program opens no more sockets or connections and starts no program once it listens, and its memory is not written to a disk after a fault | A connection that systemd hands over belongs to the network of the computer, and it can be turned into one to another service there, also from a container without a network |
| Small receive buffers in the system | Everything that is sent faster than it is read |
| Shared sound: the host's app puts the file that it plays into memory in pieces, and the guests fetch it with plain requests (`src/sounds.rs`) | Everybody had other sources, so they heard other recordings, which cannot be kept in time |
| `picture` beside the names of people | The apps show the profile's picture |

The removed marks and who created a room are never saved, because they consist of addresses.

## Tests

Every change of behaviour has a test. 36 of the new tests were run against the old behaviour first and failed, and so were those that a second reading of the finished server added (`tests/stability.rs`, one in `tests/store.rs`). What only saves memory (the last rows about saving, the small send buffers) was measured before and after with `tests/worst_case.rs`: from 225 MB and a growing database to 179 MB and 34 MB. Of metroserver's own tests, six are gone together with what they tested: four about app versions and adverts, one about handing over by a temporary host, one about not starting with a damaged room. Others only got the new numbers.

## Taking over a later version of metroserver

Compare its new state with commit `b9d0d5a933` and carry the difference over. A field number that it uses from 100 on must be compared with `proto/listentogether.proto` first.
