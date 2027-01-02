// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

// Many rooms at once, for measuring:
//   node simulator/rooms.mjs <program> [--rooms 10] [--people 4] [--songs 200] [--seconds 20]
//        [--every 5] [--delay 0] [--trouble drop|kill]
//        [--server ws://…/ws  for a server that runs already]
// In every room the host starts a queue, then moves the position every few seconds. Everybody
// pings as the apps do. With --trouble all of them lose the connection at once and come back.
import { randomBytes } from "node:crypto";
import { parseArgs } from "node:util";
import { Connection, wait } from "./connection.mjs";
import { LocalServer } from "./local.mjs";

const { values, positionals } = parseArgs({
  allowPositionals: true,
  options: {
    rooms: { type: "string", default: "10" },
    people: { type: "string", default: "4" },
    songs: { type: "string", default: "200" },
    seconds: { type: "string", default: "20" },
    every: { type: "string", default: "5" },
    delay: { type: "string", default: "0" },
    trouble: { type: "string", default: "" },
    server: { type: "string" },
  },
});
const [ROOMS, PEOPLE, SONGS, SECONDS, EVERY] = ["rooms", "people", "songs", "seconds", "every"].map((name) => +values[name]);
const local = values.server ? undefined : await new LocalServer(positionals[0]).start();
const url = values.server ?? local.url;
const usage = () => local?.usage() ?? { residentMB: 0, privateMB: 0, cpuSeconds: 0 };
const song = (room, i) => ({
  id: `spotify:track:${randomBytes(11).toString("hex")}`, title: `A song with a usual title ${room} ${i}`, artist: "Some Artist, Another Artist",
  album: "An album with a usual name", duration: 200_000 + i, thumbnail: `https://i.scdn.co/image/ab67616d0000b273${randomBytes(12).toString("hex")}`,
});
const total = { received: 0, sent: 0, messages: 0 };
const heard = [];
const pressed = new Map();
const people = [];

function connect(person) {
  const { address } = person;
  person.connection = new Connection({
    url, address, delay: +values.delay,
    onMessage: ({ type, body }) => {
      total.messages++;
      if (type === "sync_playback" && body.action === "seek" && !person.leads && pressed.has(body.track_id)) heard.push(performance.now() - pressed.get(body.track_id));
    },
  });
  return person.connection.open().then(() => person.connection.hello());
}
async function fill(number) {
  const person = async (seat, more = {}) => {
    const one = { address: `${10 + (seat >> 5)}.${number >> 8}.${number & 255}.${seat + 1}`, ...more };
    await connect(one);
    people.push(one);
    return one;
  };
  const host = await person(0, { leads: true });
  const made = (await host.connection.ask("create_room", { username: "Host" })).body;
  host.token = made.session_token;
  for (let seat = 1; seat < PEOPLE; seat++) {
    const guest = await person(seat);
    const request = host.connection.until("join_request", 60_000);
    const approved = guest.connection.until("join_approved", 60_000);
    await guest.connection.ask("join_room", { room_code: made.room_code, username: `Guest ${seat}` });
    host.connection.send("approve_join", { user_id: (await request).body.user_id });
    guest.token = (await approved).body.session_token;
    // A host accepts at most 20 people a second.
    if (PEOPLE > 10) await wait(50);
  }
  const songs = Array.from({ length: SONGS + 1 }, (_, i) => song(number, i));
  host.song = songs[0].id;
  host.number = 0;
  await host.connection.ask("playback_action", { action: "change_track", track_info: songs[0], queue: songs.slice(1), queue_title: "Many", replace_queue: true });
  await host.connection.ask("playback_action", { action: "play", track_id: host.song });
}
const rounded = (o) => Object.fromEntries(Object.entries(o).map(([k, v]) => [k, typeof v === "number" ? +v.toFixed(1) : v]));
const bytes = () => people.reduce((sum, { connection: c }) => [sum[0] + c.received, sum[1] + c.sent], [0, 0]);

const empty = usage();
let began = performance.now();
for (let at = 0; at < ROOMS; at += 25) await Promise.all(Array.from({ length: Math.min(25, ROOMS - at) }, (_, i) => fill(at + i)));
const result = { rooms: ROOMS, people: ROOMS * PEOPLE, songs: SONGS, readyMs: Math.round(performance.now() - began) };
await wait(2000);

const timers = [];
for (const one of people) {
  const often = (ms, run) => timers.push(setTimeout(() => (run(), timers.push(setInterval(run, ms))), Math.random() * ms));
  often(30_000, () => one.connection.isOpen && one.connection.send("ping", { client_time: Math.round(performance.now()), sequence: 1 }));
  if (one.leads)
    often(EVERY * 1000, () => {
      if (!one.connection.isOpen) return;
      pressed.set(one.song, performance.now());
      one.connection.send("playback_action", { action: "seek", track_id: one.song, position: Math.round(Math.random() * 1e5), host_sequence: ++one.number });
    });
}
const before = usage();
const [in0, out0] = bytes();
total.messages = 0;
began = performance.now();
await wait(SECONDS * 1000);
const after = usage();
const seconds = (performance.now() - began) / 1000;
const [in1, out1] = bytes();
heard.sort((a, b) => a - b);
Object.assign(result, {
  empty: rounded(empty), full: rounded(after),
  processorPercentOfOneCore: +(((after.cpuSeconds - before.cpuSeconds) / seconds) * 100).toFixed(2),
  toPeopleKBs: +((in1 - in0) / seconds / 1024).toFixed(1), fromPeopleKBs: +((out1 - out0) / seconds / 1024).toFixed(1), messagesPerSecond: Math.round(total.messages / seconds),
  seekHeardMs: { median: +heard[heard.length >> 1]?.toFixed(1), slowest1in100: +heard[Math.floor(heard.length * 0.99)]?.toFixed(1) },
});

if (values.trouble) {
  timers.splice(0).forEach(clearTimeout);
  await wait(2500);
  began = performance.now();
  if (values.trouble === "drop") people.forEach((one) => one.connection.drop());
  else {
    await local.kill();
    await wait(1000);
    await local.start();
  }
  const refused = {};
  const back = { people: 0, hosts: 0, withSongQueueAndPlaying: 0 };
  await Promise.all(people.map(async (one) => {
    for (let pause = 1000; pause < 60_000; pause *= 2) {
      await wait(Math.random() * pause);
      try {
        await connect(one);
        const { type, body } = await one.connection.ask("reconnect", { session_token: one.token });
        if (type === "error") throw Error(body.code);
        back.people++;
        back.hosts += !!body.is_host;
        back.withSongQueueAndPlaying += !!(body.state.current_track && body.state.queue?.length === SONGS && body.state.is_playing);
        return;
      } catch (failure) {
        refused[failure.message] = (refused[failure.message] ?? 0) + 1;
      }
    }
  }));
  Object.assign(result, { trouble: values.trouble, back, refused, allBackMs: Math.round(performance.now() - began), afterwards: rounded(usage()) });
}
console.log(JSON.stringify(result, null, 1));
await local?.stop();
process.exit(0);
