// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

// A room with a host who never loses patience. An app joins it with the code that is printed first.
//   node simulator/host.mjs [--server ws://127.0.0.1:8080/ws] [--name Anna] [--songs 20]
//        [--minutes 3] [--control] [--ask] [--delay 300] [--drop 60] [--seconds 600]
import { Host, atTheKeyboard, madeUpSong, nextSong, options, say } from "./keyboard.mjs";

const { values } = options({
  songs: { type: "string", default: "20" },
  minutes: { type: "string", default: "3" },
  control: { type: "boolean", default: false },
  ask: { type: "boolean", default: false },
});
const host = new Host({ url: values.server, name: values.name ?? "Anna", delay: +values.delay, guestsControl: values.control, openDoor: !values.ask, log: say });
host.admit = !values.ask;
await host.connect();
const code = await host.start(Array.from({ length: +values.songs }, (_, i) => madeUpSong(i + 1, +values.minutes)));
console.log(`ROOM ${code}`);
const waiting = () => [...(host.asked ?? [])];
host.onMessage = ({ type, body }) => {
  if (type === "join_request") (host.asked ??= new Map()).set(body.user_id, body.username);
};
const person = (name) => host.room?.users.find((user) => user.username === name)?.user_id;
atTheKeyboard(host, {
  play: () => host.toggle(true),
  pause: () => host.toggle(false),
  next: () => host.next(),
  previous: () => host.previous(),
  seek: (seconds) => host.seek(seconds * 1000),
  add: () => host.add(nextSong()),
  control: (state) => host.set({ guests_control: state !== "off" }),
  door: (state) => host.set({ open_door: (host.admit = state !== "off") }),
  yes: () => waiting().forEach(([user_id]) => (host.asked.delete(user_id), host.ask("approve_join", { user_id }))),
  no: () => waiting().forEach(([user_id]) => (host.asked.delete(user_id), host.ask("reject_join", { user_id }))),
  kick: (name) => host.ask("kick_user", { user_id: person(name) }),
  lead: (name) => host.ask("transfer_host", { new_host_id: person(name) }),
  end: () => host.end(),
}, values);
