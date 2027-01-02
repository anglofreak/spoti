// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

// A guest who never loses patience, for a room that an app has made.
//   node simulator/guest.mjs <room code> [--server ws://127.0.0.1:8080/ws] [--name Ben]
//        [--people 1] [--tv] [--delay 300] [--drop 60] [--seconds 600]
import { Guest, atTheKeyboard, nextSong, options, say } from "./keyboard.mjs";

const { values, positionals } = options({ people: { type: "string", default: "1" }, tv: { type: "boolean", default: false } });
const [code] = positionals;
if (!code) {
  console.error("Which room? node simulator/guest.mjs <room code>");
  process.exit(2);
}
const guests = [];
for (let i = 0; i < +values.people; i++) {
  const name = (values.name ?? "Ben") + (i ? ` ${i + 1}` : "");
  const guest = new Guest({ url: values.server, name, delay: +values.delay, guestOnly: values.tv, log: i ? undefined : say });
  await guest.connect();
  const answer = await guest.join(code);
  if (answer.type === "error") process.exit(1);
  guests.push(guest);
}
const [guest] = guests;
const queued = (number) => guest.room?.queue?.[number - 1]?.id;
atTheKeyboard(guest, {
  play: () => guest.press("play"),
  pause: () => guest.press("pause"),
  next: () => guest.press("next"),
  previous: () => guest.press("previous"),
  seek: (seconds) => guest.press("seek", { position: seconds * 1000 }),
  add: () => guest.suggest(nextSong()),
  remove: (number) => guest.press("remove", { track_id: queued(number) }),
  move: (number, before) => guest.press("move", { track_id: queued(number), before_id: queued(before) }),
  sync: () => guest.ask("request_sync"),
}, values);
