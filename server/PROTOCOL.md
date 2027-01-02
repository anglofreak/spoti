# Listen together: the protocol

Three files describe everything that an app needs: `proto/listentogether.proto` (the fields), this file (who sends what, when, and what comes back) and `fixtures/fixtures.json` (examples as JSON and as bytes, used as tests by the server and both apps).

**In short:** one WebSocket for each app. One participant is the *host*: their player decides, and the server passes its reports on to everyone. The host's app can share the file that it plays, and then everyone hears that same recording ([6.5](#65-shared-sound)); otherwise everyone plays the songs from their own sources. No account or login ever passes through the server, and nothing of the sound is written to a disk.

- [1. Connection](#1-connection)
- [2. Messages and bytes](#2-messages-and-bytes)
- [3. Hello and features](#3-hello-and-features)
- [4. Who may send what](#4-who-may-send-what)
- [5. What happens in which order](#5-what-happens-in-which-order)
- [6. Songs, queue and position](#6-songs-queue-and-position)
- [7. Texts and pictures](#7-texts-and-pictures)
- [8. Limits](#8-limits)
- [9. Errors](#9-errors)
- [10. The examples](#10-the-examples)

## 1. Connection

| | |
| --- | --- |
| Address | `wss://<server>/ws`, WebSocket version 13. No room code, name or token in the address. |
| `Origin` | None (phone), `https://xpui.app.spotify.com` (desktop) or the server's own address. Every other one gets HTTP 403. |
| Messages | Binary only. Text messages are ignored. |
| Staying open | The server sends a WebSocket ping every 30 s. An app that sends nothing at all for 60 s, not even the answer to it, is disconnected. WebSocket libraries answer by themselves. |
| Refused before the upgrade | HTTP 429 "too many connections" (32 from one address), 503 "server at connection capacity" or "server restarting" |

How a connection ends, and what the app does:

| Close code | Reason | The app |
| --- | --- | --- |
| 1012 | `server restarting` | Reconnects, see [5.6](#56-lost-connections) |
| 1008 | `blocked client`, `client too old` | Does not try again. The error message before it says why. |
| 4001 | `replaced` | Another connection took over this seat with the same token. Does **not** reconnect, otherwise the two would replace each other for ever. |
| none, 1006 or anything else | | Reconnects |

The server also ends a connection without a word when it sends a message that is too large, breaks the WebSocket rules, or does not read what it receives.

## 2. Messages and bytes

Every WebSocket message is one `Envelope`:

| Field | Meaning |
| --- | --- |
| `type` | Name of the message, such as `join_room` |
| `payload` | The message itself, encoded as protobuf. The message `XxxPayload` belongs to the type `xxx`; `sync_playback` uses `PlaybackActionPayload`, `client_capabilities` and `server_capabilities` use the messages of these names. `ack` and `request_sync` have an empty payload. |
| `compressed` | `payload` is compressed with gzip. Allowed from the first message on; an app that said `supports_compression` may get such messages. Worth it above 100 bytes. |
| `request_id` | A number chosen by the app, not 0. The direct answer to this message, also an error, carries the same number. Messages that the server sends by itself carry 0. |

Rules for reading, on both sides:

- Unknown fields and unknown message types are skipped. This is how old and new apps get along.
- A field that is missing has its default value: 0, `false`, empty. Fields with a default value are not written.
- `int32` and `int64` may be negative and then take 10 bytes. `state_hash` is unsigned.
- Damaged bytes must not end the app or the server. The server answers `invalid_message` or `invalid_payload` and goes on.
- A field number is never given to another field. Additions by Spoti have numbers from 100 on.

## 3. Hello and features

The first message of every connection is `client_capabilities`; the server answers `server_capabilities`. Afterwards it cannot be sent again.

| Field | Value |
| --- | --- |
| `supports_protobuf` | Always `true` |
| `supports_compression` | `true` |
| `client_version` | App and version, for example `spotishit 2.4.0`. The server does not store or evaluate it. |
| `protocol` | `1`. If a change ever breaks old apps, the server asks for a higher number and answers `client_too_old`: the app then shows "Update Spoti to join". |
| `guest_only` | `true` on a television: this device is never made host. `server_capabilities.can_host` confirms it. |
| `features` | What the app understands, see below. The answer lists those that both have. |

**A feature is used only if the answer lists it.** Both apps ask for all of them:

| Feature | Effect | Without it |
| --- | --- | --- |
| `request_id` | Requests without an answer of their own get an `ack` | No `ack`; errors still come |
| `origin_tag` | `sync_playback.origin_user_id` says whose app caused it. The server always fills it in. | – |
| `drift_report` | `pong.drift_ms`, see [6.4](#64-clock-and-distance) | – |
| `desync_canary` | `ping.state_hash`, see [6.4](#64-clock-and-distance) | – |
| `server_restarting` | A message before a planned restart | Only close code 1012 |
| `suggestion_ack` | `suggestion_submitted` answers `suggest_track`; the same song twice is answered with the first id | `duplicate_suggestion` |
| `replace_queue` | `change_track` with an empty queue empties the queue | – |
| `host_sequence` | Late reports of the host are refused | – |
| `track_revision` | `buffer_ready` names the song change that it belongs to | – |
| `update_track` | Better details of the current song arrive | The action is not sent to this app |
| `guest_actions` | Guests can control and remove their own songs | A guest's app without it hides the buttons. If the **host's** app lacks it, the server answers `not_supported`. |
| `room_settings` | Changed settings arrive | This app gets no `room_settings`; it sees the settings in `RoomState` when it enters |
| `end_room` | "End room" ends it for everyone | The app offers only "Leave" |
| `sound` | The host shares the files that it plays, see [6.5](#65-shared-sound). Not in the answer when the server has no memory for it (`SOUND_MEMORY_MB=0`). | Everyone plays from their own sources |
| `room_preview` | An invitation can show whose room it is | The app asks "Join a Jam?" without a name |

The additions `owner_id`, `temporary`, `removed_before`, `picture`, `code`, `retry_after_ms`, `isrc`, `explicit` and `added_by` need no feature: an app that does not know them skips them, and one that does not get them sees the default value.

## 4. Who may send what

"Answer" goes to the sender, with their `request_id`. "Others get" goes out without being asked for, with `request_id` 0. Every message can also be answered with `error`, and if there is no answer in the table, with `ack`.

### Everyone

| Type | When | Answer | Others get |
| --- | --- | --- | --- |
| `client_capabilities` | First | `server_capabilities` | – |
| `create_room` | In no room | `room_created` | – |
| `preview_room` | Somebody opened an invitation. Nobody in the room hears of it. | `room_preview`: `host_name`, `host_picture`, `people`. Wrong codes count as with `join_room`. | – |
| `join_room` | In no room | `ack`, later `join_approved` or `join_rejected` | Host: `join_request` |
| `reconnect` | In no room, new connection | `reconnected` | All others: `user_reconnected`; perhaps `host_changed` |
| `leave_room` | Any time. Also withdraws a join request. | `ack` | All others: `user_left`; perhaps `host_changed` |
| `ping` | Any time, also outside a room | `pong` (never `ack`) | – |

### Members of a room

| Type | When | Answer | Others get |
| --- | --- | --- | --- |
| `request_sync` | The app has lost track. Once in 5 s. | `sync_state` | – |
| `buffer_ready` | The app can play the current song | Guest: `sync_playback` seek, `sync_playback` play or pause, then `buffer_complete`. Host: only `buffer_complete`. | – |
| `suggest_track` | A guest adds a song | `suggestion_submitted` | Host: `suggestion_received` |
| `guest_action` | A guest uses a button of the player | `ack` (sent on, not yet done) | Host: `guest_action` with `user_id` and `username` |

### Only the host

| Type | When | Answer | Others get |
| --- | --- | --- | --- |
| `playback_action` | Something changed in the host's player | `ack` | **Everyone, also the host:** `sync_playback` |
| `approve_join` | After `join_request` | `ack` | The new guest: `join_approved`. All members, also the host: `user_joined`. |
| `reject_join` | After `join_request` | `ack` | The person: `join_rejected`, code `declined` |
| `kick_user` | – | `ack` | The person: `kicked`, code `removed`. All others, also the host: `user_left`. |
| `approve_suggestion` | After `suggestion_received` | `ack` | The guest: `suggestion_approved`. Without `placed` also everyone: `sync_playback` with `queue_add`. |
| `reject_suggestion` | After `suggestion_received` | `ack` | The guest: `suggestion_rejected` |
| `room_settings` | A switch was changed. Always both switches. | `ack` | **Everyone, also the host:** `room_settings` |
| `offer_sound` | The host's app knows which file it plays for a song, or that it cannot share it. Feature `sound`. | `sound_offered` | **Everyone with the feature, also the host:** `sounds` |
| `transfer_host` | – | `ack` | Everyone: `host_changed` |
| `leave_room` with `end_for_all` | "End room" | `ack` | Everyone, also the host: `kicked`, code `ended`. People waiting to be let in: `join_rejected`, code `ended`. |

`ack` says that the server has carried the request out. It arrives **after** the messages that the same request caused.

**A temporary host** (see [5.6](#56-lost-connections)) can do everything except what would take the room away from its owner: `transfer_host`, `room_settings`, `end_for_all` and removing the owner are answered with `temporary_host`. An app knows that it leads temporarily from `RoomState.owner_id` or `host_changed.temporary`, and hides these.

`buffer_wait` and the actions `skip_next`, `skip_prev` and `set_volume` come from the original protocol. This server never sends `buffer_wait`; our apps ignore volume and do not send these actions.

## 5. What happens in which order

`→` from the app to the server, `←` to the app. Within one connection the order is exactly as shown, except for `pong`, which may overtake other messages.

### 5.1 Making a room

| Host | |
| --- | --- |
| → | `client_capabilities` |
| ← | `server_capabilities` |
| → | `create_room` with the name and picture of the person's profile |
| ← | `room_created`: `room_code` for the invitation, `user_id` of the host, `session_token` |
| → | `playback_action` `change_track` with the current song and the queue, then `play` if it plays |
| ← | `sync_playback` for each of the two, then its `ack` |

- The **room code** has 8 characters out of `1234567890QWERTYUPASDFGHJKLZXCVBNM`: there is no letter I and no letter O. Small letters are accepted. An app may read a typed O as 0 and I as 1.
- The **`session_token`** is the key to this seat. It is kept in memory or in private storage until the room ends, is never shown, logged or put into a link, and is sent only in `reconnect`.
- The host never takes `sync_playback` with its own `origin_user_id` as a command.

### 5.2 Joining

| Guest | Host |
| --- | --- |
| → `join_room` with code, name and picture | |
| | ← `join_request`: `user_id`, `username`, `removed_before`, `picture` |
| ← `ack` | |
| (waits) | → `approve_join` |
| ← `join_approved`: room code, own `user_id`, `session_token`, `state` | ← `user_joined` (all members get it) |
| | ← `ack` |

- `state` holds everything: people, current song, playing or paused, position, queue, settings, shared sound.
- `user_joined` names the picture too. A person without a usable picture has none, and the app shows the first letters of the name.
- Declined: ← `join_rejected`. Its `code` is `declined` (by the host), `ended` (the host has ended the room) or `closed` (the room is over for another reason). The connection stays and can be used again.
- **Cancel** is `leave_room`. The host gets no message; accepting then gives `join_request_not_found`, or `user_disconnected` if the person has just gone. The host's app simply takes the question away.
- If the host is away, the request waits and is delivered when they return or another host is chosen.
- Every host gets the waiting requests and suggestions again after `reconnected` and after becoming host. Questions with a known `user_id` or `suggestion_id` are not shown twice.
- **"Accept everyone with the link"** (`open_door`) is carried out by the host's app: it answers `join_request` with `approve_join` by itself, at most 20 a second. A person with `removed_before` is always asked for. The mark belongs to the internet address, so it may also appear for somebody else at the same address.

### 5.3 Leaving, removing, ending

| What | Order |
| --- | --- |
| A guest leaves | → `leave_room`, ← `ack`. Others: ← `user_left`. |
| The host leaves without ending | → `leave_room`, ← `ack`. Others: ← `user_left`, ← `host_changed` with `temporary` false. |
| … and nobody is left who can lead | Others: ← `user_left`, ← `kicked` with code `closed` |
| The host ends the room | → `leave_room` with `end_for_all`, ← `kicked` with code `ended`, ← `ack`. Others: ← `kicked` with code `ended`. |
| The host removes a guest | Guest: ← `kicked` with code `removed`. Others: ← `user_left`. |

After `kicked` the app is in no room and its token is worthless; the connection stays. The app chooses its words from `code`; `reason` is an English text and is not shown. An unknown or empty `code` means that the room is over.

### 5.4 Handing over

→ `transfer_host`. Everyone, also both hosts: ← `host_changed`. The new host also gets the waiting requests and suggestions. From then on only their reports count, and `host_sequence` starts again at 1.

### 5.5 Adding songs and controlling

A guest adds a song:

| Guest | Host's app, by itself |
| --- | --- |
| → `suggest_track` | |
| | ← `suggestion_received`: id, who, song with `suggested_by` and `added_by` filled in by the server |
| ← `suggestion_submitted` | |
| | puts the song into its queue, behind songs that were added earlier; gives it a new id if the song is there already (see [6.1](#61-the-id-of-a-song)) |
| ← `sync_playback` `sync_queue` | → `playback_action` `sync_queue`, **with `suggested_by` and `added_by` of the song** |
| ← `suggestion_approved` | → `approve_suggestion` with `placed` |

- Without `placed`, the server itself puts the song at the front of the queue and tells everyone with `queue_add`.
- The host's app sends the queue before `approve_suggestion`, and one `sync_queue` for several songs that arrive together.
- If a guest is away, `suggestion_approved` or `suggestion_rejected` reaches them after `reconnected`.

A guest uses the player's buttons:

| `action` | Fields | Meaning |
| --- | --- | --- |
| `play`, `pause` | `track_id` | |
| `seek` | `track_id`, `position` | Milliseconds |
| `next`, `previous` | `track_id` | The song that was playing when the button was pressed |
| `move` | `track_id`, `before_id` | Put the song before `before_id`; without `before_id` to the end |
| `remove` | `track_id` | Take the song out of the queue |

- `track_id` in the first five is the current song. If the room has another one by now, the server answers `stale_track` and the app does nothing: two people who press "next" together skip one song, not two. It may be left out, but then this protection is missing.
- Without `guests_control` everything is refused with `not_allowed`, except `remove` for a song in the queue whose `added_by` is the guest's own `user_id`.
- The host's app carries the action out like a press of its own button. The others see the result as an ordinary `sync_playback`. The guest's app waits for it and does not act by itself.
- `user_id` and `username` are filled in by the server. What a guest writes there is thrown away.

### 5.6 Lost connections

**The app** keeps playing from the queue that it knows, reconnects after 1, 2, 4, 8 … 60 s, each time with a random extra of up to half of it, and sends:

| | |
| --- | --- |
| → | `client_capabilities` |
| ← | `server_capabilities` |
| → | `reconnect` with `session_token` |
| ← | `reconnected`: `user_id`, `state`, `is_host` |

- `session_not_found` or `session_expired`: the room or the seat is gone. The app forgets the token and stops following.
- `is_host` decides, not what the app was before. A host continues with a new report of what plays **now**; `host_sequence` starts again at 1.
- The newest connection gets the seat; an older one is closed with 4001.

**The others** see:

| After | |
| --- | --- |
| At once, or up to 60 s when a connection dies silently | ← `user_disconnected`. The seat stays reserved. |
| 30 s without the host | ← `host_changed` with `temporary` true. The connected person with the quickest answers leads. If nobody can, the room waits. |
| The host returns | ← `user_reconnected`, ← `host_changed` with `temporary` false |
| 15 minutes | ← `user_left`. If it was the owner, the temporary host now leads for good, **without another message**. |

A room without any connected person is kept for these 15 minutes. If the person who returns first finds no host at all, they become the host.

**Planned restart of the server:** ← `server_restarting` with `eta_ms`, then close code 1012. The app shows nothing and reconnects after `eta_ms` with a random extra of up to 3 s. Rooms, queues and seats survive it. After a crash up to 2 s of changes can be missing; the host's next report corrects them. The mark `removed_before` does not survive a restart, because addresses are never saved.

## 6. Songs, queue and position

### 6.1 The id of a song

1. `spotify:track:<22 characters>` or `spotify:episode:<22 characters>`, if there is one. Every side takes exactly this one.
2. Otherwise `x:` and 32 small hexadecimal digits: the start of the SHA-256 of `title`, `artist`, `album` and `duration` in milliseconds as decimal digits, in UTF-8, each followed by a line feed. Every side looks for the same recording by these texts and `isrc`.
3. The second copy of a song in the same room gets `#2` at the end, the third `#3`. **All ids in the queue and the current song are different**, because the server removes every song with an id. For everything except the protocol the app cuts off `#` and what follows.

An id has at most 200 bytes and no control or invisible characters. Songs with an empty or invalid id are left out of a queue without an error.

`duration` is in milliseconds. A path, an address of a file or the name of a source is never sent.

### 6.2 What the host sends

| `action` | Fields | What the server does |
| --- | --- | --- |
| `change_track` | `track_info`, `queue`, `queue_title`, `replace_queue` | New current song, **paused at 0**. With `replace_queue` or a queue that is not empty, the queue is replaced; otherwise the queue loses everything up to and including this song. |
| `play` | `track_id`, `position`, `captured_at_server_time` | Plays from this position |
| `pause` | `track_id`, `position` | Paused at this position |
| `seek` | the same | New position, playing or paused as before |
| `sync_queue` | `queue`, `queue_title` | Replaces queue and title |
| `queue_add` | `track_info`, `insert_next` | One song at the front or the end. `duplicate_track` if its id is there already. |
| `queue_remove` | `track_id` | Without all songs with this id |
| `queue_clear` | – | Empty |
| `update_track` | `track_info` | Better details of the current song, nothing else changes |

- **Every action** carries `host_sequence`, counted up by one from 1 in every connection and after every change of host. An older one than the last is answered with `stale_action` and changes nothing.
- `captured_at_server_time` is the server's time at which `position` was read. The server adds what has passed since (up to 30 s). Without it, the server adds half of the last round trip.
- `track_id` must be the current song, otherwise `stale_track`.
- **A new song is two messages:** `change_track`, directly followed by `play`. A guest that already plays this song (gapless) does not stop at the first one: it waits for the next message for up to 500 ms.
- The queue holds the **following** songs, without the current one: the next 200, renewed when fewer than 100 are left.
- **When to report:** when song, playing or position changes by a press; when the position is more than 15 ms from what the last report predicts, seen twice in a row; otherwise every 30 s.

### 6.3 What arrives

`sync_playback` is the host's action after the server has checked it. `position` belongs to `server_time`, `revision` counts up with every change, and `queue` is complete in every action that touches the queue (`change_track`, `sync_queue`, `queue_add`, `queue_remove`, `queue_clear`) and empty in all others.

`RoomState` and `SyncStatePayload` hold the same with `last_update` in place of `server_time`. While `is_playing`:

```
position now = position + (server's time now - server_time)
```

A message with a smaller `revision` than one that was already applied is skipped, except in `sync_state`, `join_approved` and `reconnected`, which always count.

### 6.4 Clock and distance

`ping` eight times 250 ms apart, then every 15 s, so that one answer out of eight is soon a quick one and two slightly different clocks stay together. `client_time` is the app's running time (never the wall clock), `sequence` counts up. From the answer, with `received` read from the same running time:

```
round trip = (received - client_time) - (server_send_time - server_receive_time)
offset     = ((server_receive_time - client_time) + (server_send_time - received)) / 2
server's time = running time + offset
```

The app uses the offset of the answer with the shortest round trip among the last eight.

A guest may add its own position (`has_position`, `track_id`, `position`, `position_captured_at_server_time`). `pong.drift_ms` then says how far ahead of the room it is, if `drift_valid`. A position from before the last report or older than 10 s is not compared.

`state_hash` (with `has_state_hash`) is the CRC-32 (IEEE) of the id of the current song (or nothing) and a line feed, followed by each id of the queue with a line feed. If the server has another one, `pong.state_mismatch` is true and a `sync_state` follows, at most once in 5 s. The app leaves the number out for 2 s after something has changed, because a change on its way would look like a mistake.

### 6.5 Shared sound

Two apps with other sources play other recordings of a song: another length, another beginning, another loudness. So the host's app shares the **file** that it plays, and the guests' apps play the same one by the same clock. The position, the queue and everything else stay as they are.

| Host | Guest |
| --- | --- |
| → `offer_sound`: `track_id`, `size` in bytes, `mime` | |
| ← `sound_offered`: `track_id`, `sound_id`, `key` | ← `sounds`: every shared song with `track_id`, `sound_id`, `size`, `mime` |
| `POST /sound/<sound_id>/<piece>/<key>` for each piece, as soon as the app has it | `GET /sound/<sound_id>/<piece>` for the pieces that the player needs |

- The address is that of the server with `https` in place of `wss`. The requests need no header. The long random texts are the permission: an app shows them nowhere, and sends `key` to nobody else.
- **Pieces** have 262,144 bytes and are numbered from 0; only the last one is shorter. They may come in any order. The host sends the first one, then those from the place that plays on, then the rest.
- The host offers the song that plays and the next one. `track_id` is compared without `#` and what follows.
- `size` 0 says: this one cannot be shared. In `sounds` it has an empty `sound_id`, and guests go to their own sources at once. They do the same when nothing is said about a song for 3 s, when a piece answers 404, and when their player has stood still for 5 s. A protected stream is never shared.
- A new offer for the same song takes the place of the old one, for example when the host's app had to change the source.
- `sounds` always holds all songs of the room. The server keeps three, and forgets a song that is not finished when another person leads.

| Answer | `GET` | `POST` |
| --- | --- | --- |
| 200 | The piece | It is there |
| 204 | The host's app has not sent it within 20 s. Ask again. | – |
| 400 | – | The length is wrong, or it took longer than 60 s |
| 404 | There is no such sound, or no longer | The same, or the wrong key |
| 503 | The server sends as much as it may. Ask again in a second. | – |

## 7. Texts and pictures

The server cleans every text before it passes it on, and **the app cleans it again** before showing it. `simulator/rules.mjs` is a short model, and the examples hold inputs and results.

1. Every kind of white space becomes one plain space; several in a row become one; none at the ends.
2. Control characters, direction marks and characters without a shape are removed: U+0000–001F, 007F–009F, 00AD, 034F, 061C, 115F–1160, 17B4–17B5, 180B–180F, 200B, 200E–200F, 202A–202E, 2060–206F, 2800, 3164, FDD0–FDEF, FE00–FE0E, FEFF, FFA0, FFF0–FFFC, 1BCA0–1BCA3, 1D173–1D17A, E0000–E0FFF, surrogates, and the last two of every plane.
3. U+200C and U+200D, which some scripts and emoji need, stay only between two characters from U+0600 on, and U+200D always directly after U+0D4D, where it makes the last letter of many Malayalam names. U+FE0F stays only once and after a character from U+2000 on.
4. After three marks above or below a letter (the list is in the model), further ones are removed.
5. The rest is cut at a character: **names at 30 characters** (code points, at most 120 bytes), all other texts at 200 bytes.

A name that is empty afterwards is refused with `invalid_username`. Two people may have the same name; only `user_id` tells them apart. A name is never put into a translated sentence without isolating its direction, and never treated as HTML or as a link.

**Pictures** (`thumbnail` of a song, `picture` of a person) are only passed on if they match `^https://i\.scdn\.co/image/[0-9a-f]{32,64}$`; everything else becomes empty. The app checks the same before loading, because a host could otherwise learn the addresses of the guests, and does not follow a redirect to another host. Without a picture the app takes the one of its own match.

`isrc` is passed on if it has 12 capital letters and digits, `explicit` if it is 1 or 2, `added_by` if it looks like a `user_id`.

## 8. Limits

| What | Limit | Beyond it |
| --- | --- | --- |
| Rooms on the server | 300 | A room in which nobody but its host has ever been may end for a new one (`kicked`, `closed`): first those of an address with more than two rooms, then those in which nothing has happened for 10 minutes. Otherwise `room_limit_reached`. |
| Connections | 1,500; 32 from one address | HTTP 503, 429. When all places are taken, an address with more than eight gives one up for a newcomer; that connection ends without a close code. |
| New rooms from one address | 10 a minute, 20 at the same time | `rate_limited`, `too_many_rooms` |
| People in a room, including reserved seats | 100 | `room_full` |
| Waiting join requests | 100 in a room; 40 a minute from one address | `too_many_pending`, `rate_limited` |
| Wrong room codes from one address | 10 in 10 minutes | `too_many_codes`, also for right codes, until the 10 minutes are over |
| Messages in one connection | 60 a second | First `rate_limited` with `request_id` 0, the others **are dropped without a word** until the second is over |
| Bytes in one connection | 512 KiB at once, 64 KiB a second in the long run | The same |
| Everything that arrives on a connection, pings and pongs too | 600 frames or 1 MiB in a second | It is not read until the second is over |
| Changes that send the whole queue (`change_track`, `queue_add`, `queue_remove`, `queue_clear`, `sync_queue`, `approve_suggestion` without `placed`) | 2 MiB of queue to each person at once, 64 KiB a second in the long run. 40 changes of 200 usual songs fit at once. | `rate_limited`; the room stays as it was |
| Size of a message | Host 128 KiB, before unpacking and 256 KiB after; everyone else 16 KiB and 32 KiB | The connection ends; `message_too_large` after unpacking |
| Queue | 1,000 songs and 100 KiB, see below | Later songs are left out; `queue_too_large` |
| Waiting suggestions | 10 for each guest, 100 in a room | `too_many_suggestions`, `suggestions_full` |
| Suggestions; `guest_action` | 60 a minute; 10 in 5 s for each connection | `rate_limited` |
| `request_sync` | Once in 5 s | `sync_rate_limited` |
| `reconnect` for one seat | 20 a minute | `rate_limited` |
| A room in which nobody does anything | 12 hours | `kicked` with code `closed` |
| Shared sound | 80 MiB for a song, 3 songs in a room, 320 MiB in all rooms, half of that for one address | `sound_refused`, `sound_busy`; everyone is told that the song is not shared |
| What all guests together may fetch | 256 MiB at once, 4 MiB a second in the long run. New songs are refused earlier. | 503; `sound_busy` |

An address is a whole IPv4 address, or the first 64 bits of an IPv6 address (48 where rooms or connections are given up). People behind one connection count together.

**Size of a queue:** for each song 32 and the number of UTF-8 bytes of `id`, `title`, `artist`, `album`, `thumbnail`, `suggested_by`, `isrc` and `added_by`. The host's app leaves out the last songs until the sum is at most 102,400. 200 usual songs count about 43,000.

## 9. Errors

`error` has a `code`, an English `message` for developers, and `retry_after_ms` (0: waiting does not help). The app decides by `code`; an unknown one is treated like a failed request. **An error never changes the room.**

| Code | Meaning | What the app does |
| --- | --- | --- |
| **Connection** | | |
| `client_too_old` | `protocol` is too low, or no `client_capabilities` came first. The connection closes. | "Update Spoti to join" |
| `blocked_client` | This kind of client is refused. The connection closes. | "Listen together isn't available right now" |
| `rate_limited` | Too much in too little time | Waits `retry_after_ms`, then sends the current state again |
| `invalid_message`, `message_too_large`, `unknown_message_type`, `invalid_payload` | The message could not be read | A mistake in the app: note it, go on |
| `unsupported_client`, `capabilities_already_set`, `capabilities_too_late` | `client_capabilities` was wrong or came twice or too late | The same |
| **Making and joining** | | |
| `missing_username`, `invalid_username` | No name is left after cleaning | Asks for the name |
| `already_in_room`, `already_pending` | The connection is in a room or waits for one | `leave_room` first |
| `host_not_allowed` | `guest_only` was sent, by this app or by the person who should become host | Offers only joining |
| `room_limit_reached`, `too_many_rooms` | No more rooms, on the server or from this address | "Listen together isn't available right now" |
| `missing_room_code`, `invalid_room_code`, `room_not_found` | There is no such room | Asks for the code again |
| `too_many_codes` | Too many wrong codes from this address | "Try again later", with `retry_after_ms` |
| `room_full` | 100 people. The host can get it after `approve_join`; the request then stays. | "This room is full" |
| `too_many_pending`, `host_busy` | Too many people wait, or the host's connection is behind | Tries again after `retry_after_ms` |
| `room_invalid` | The room has no host at this moment | The same as "room not found" |
| `missing_session_token`, `session_not_found`, `session_expired` | The seat is gone | Forgets the token, stops following |
| **In a room** | | |
| `not_in_room` | The connection has no seat | Stops following |
| `not_host` | Only the host may do this | Waits for `host_changed` or asks for `request_sync` |
| `temporary_host` | Only the owner may do this | Hides the button |
| `missing_user_id`, `user_not_found`, `user_disconnected`, `join_request_not_found` | The person is gone or was already answered | Takes the question away |
| `cannot_kick_self`, `cannot_transfer_to_self` | – | Nothing |
| `missing_suggestion_id`, `suggestion_not_found` | Already answered | Nothing |
| `missing_track_info`, `invalid_track_info`, `missing_track_id`, `invalid_track_id` | The song has no usable id | Leaves the song out |
| `duplicate_suggestion`, `suggestions_full`, `too_many_suggestions` | See limits | Says so at the song |
| `missing_action`, `unknown_action`, `invalid_position`, `invalid_volume` | A mistake in the app | Notes it, goes on |
| `no_track` | `play` without a song | Sends `change_track` first |
| `stale_track`, `stale_action` | The room is further than the message | Nothing |
| `duplicate_track`, `queue_full`, `queue_too_large` | The queue cannot take it; it stays as it was | Host: sends a shorter queue |
| `sync_rate_limited` | Asked again too soon | Waits `retry_after_ms` |
| `not_allowed` | The host has not allowed guests to do this | Hides the button |
| `not_supported` | The host's app cannot do this | Hides the button |
| `host_unavailable` | The host is away at this moment | Nothing; the button can be pressed again |
| `not_guest` | The host sent `guest_action` | Uses `playback_action` |
| `sound_refused`, `sound_busy` | The file is too large or of an unknown kind; there is no room for it at the moment | Nothing; the guests use their own sources |

## 10. The examples

`fixtures/fixtures.json`, written by `fixtures/make.mjs` and compared byte for byte with Google's `protoc`:

| Key | What a test does with it |
| --- | --- |
| `messages` | Encodes `json` as `message` in an uncompressed envelope with `type` and `request_id`, and gets `frame`. Decodes `frame` and gets `json`. `from` says who sends it; an app needs to encode only its own. `message` is `null` when the payload is empty. |
| `compressed`, `later` | Only decodes `frame` and gets `json` |
| `damaged` | Decodes `frame` and gets an orderly refusal |
| `names`, `texts` | Cleans `in` and gets `out` ([7](#7-texts-and-pictures)) |
| `pictures` | Checks `address` and gets `allowed` |
| `state_hash`, `song_cost` | Computes `hash` ([6.4](#64-clock-and-distance)) and `cost` ([8](#8-limits)) |

Frames are hexadecimal. Fields with their default value are absent in `json`, also inside lists. Whole numbers beyond ±(2⁵³ − 1) are written as text.

For trying an app against others without a second device, see `simulator/README.md`.
