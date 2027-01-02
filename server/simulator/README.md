# The simulator

People for a room, without a phone. Needs Node 22.2 or later (tried with 26) and no packages. Nothing is played: positions are only computed.

## One person for testing an app

Start a server (`PORT=8080 target/release/metroserver`), then in the folder `server`:

```sh
node simulator/host.mjs                 # prints ROOM <code>, lets everybody in and plays made-up songs
node simulator/guest.mjs <code>         # joins the room that an app has made
```

Both stay until they are ended, come back after a lost connection and print what happens. Commands are typed while they run:

| Host | Guest |
| --- | --- |
| `play` `pause` `next` `previous` `seek 60` `add` | the same, as presses of a guest |
| `control on`, `control off` | `remove 1`, `move 3 1` (places in the queue) |
| `door on`, `door off`, then `yes` or `no` | `sync` |
| `kick Ben`, `lead Ben`, `end` | |

`state`, `drop` (pulls the cable), `leave`, `quit` and `help` belong to both.

| Option | |
| --- | --- |
| `--server wss://…/ws` | Another server. Default: `ws://127.0.0.1:8080/ws` |
| `--name Anna` | |
| `--delay 300` | Every message needs this many milliseconds, in each direction |
| `--drop 60` | Loses the connection every 60 seconds |
| `--seconds 600` | Ends by itself |
| Host: `--songs 20 --minutes 3 --control --ask` | How many songs and how long; guests may control; `--ask` waits for `yes` or `no` |
| Guest: `--people 20 --tv` | Several people in one program (at most 32 come from one address); a device that never leads |

An Android emulator reaches the computer at `10.0.2.2`, a phone on USB with `adb reverse tcp:8080 tcp:8080` at `127.0.0.1`.

The songs of the simulator exist nowhere. An app that is tested for finding and playing music needs real ones: let the app be the host.

## For the server itself

| | |
| --- | --- |
| `node simulator/check.mjs <program>` | Compares every order in PROTOCOL.md with the server, 35 s |
| `node simulator/attack.mjs <program>` | What strangers can try, about 2 minutes |
| `node simulator/rooms.mjs <program> --rooms 300 --people 4 --songs 200 --trouble kill` | Memory, processor, delays; all lose the connection at once (`drop`) or the server ends (`kill`) |
| `node simulator/tunnel.mjs ws://127.0.0.1:7780/ws` | Whether the server believes the address that a tunnel names |

`<program>` is the path of `metroserver`. They start it by themselves with a free port and a database in a temporary folder.

`wire.mjs` reads and writes the messages, `rules.mjs` is a short model of the rules that all sides share, `connection.mjs` is one connection, `person.mjs` a host or guest with a clock, a queue and returning.
