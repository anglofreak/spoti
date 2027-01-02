// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

// What a stranger can try over real connections, against a server of its own:
//   node simulator/attack.mjs <program> [names of single attacks]
// Beside every attack one ordinary room goes on. Its slowest answer shows whether anybody else
// notices. The attacks that need no connection are in tests/limits.rs.
import { randomBytes, randomInt } from "node:crypto";
import { readFileSync } from "node:fs";
import { gzipSync } from "node:zlib";
import { Connection, wait } from "./connection.mjs";
import { LocalServer } from "./local.mjs";
import { madeUpSong } from "./person.mjs";
import { encode } from "./wire.mjs";

const [program, ...wanted] = process.argv.slice(2);
const results = [];
let server;
let nobody = 0;
const newAddress = () => `172.${16 + ((nobody >> 16) & 15)}.${(nobody >> 8) & 255}.${nobody++ & 255}`;
const stranger = async (address = newAddress(), hello = true) => {
  const one = await new Connection({ url: server.url, address }).open();
  if (hello) await one.hello();
  return one;
};
async function room(guests = 1, address) {
  const host = await stranger(address);
  const made = (await host.ask("create_room", { username: "Host" })).body;
  const all = [host];
  for (let i = 0; i < guests; i++) {
    const guest = await stranger();
    const request = host.until("join_request");
    const approved = guest.until("join_approved");
    guest.send("join_room", { room_code: made.room_code, username: `Guest ${i}` });
    host.send("approve_join", { user_id: (await request).body.user_id });
    guest.token = (await approved).body.session_token;
    all.push(guest);
  }
  return { host, guests: all.slice(1), all, code: made.room_code, token: made.session_token };
}
const envelope = (type, payload, compressed = false) => Buffer.from(encode("Envelope", { type, payload, compressed, request_id: 7 }));
/** A queue of nearly 100 KiB, the largest that a room can have. */
const largeQueue = () => Array.from({ length: 395 }, (_, i) => ({ id: `s${i}`, title: randomBytes(100).toString("hex"), artist: "x" }));
const count = (list) => list.reduce((sum, one) => ((sum[one] = (sum[one] ?? 0) + 1), sum), {});
const gone = (list) => list.filter((one) => !one.isOpen).length;

const attacks = {
  async "guessing room codes"() {
    const said = [];
    await Promise.all(Array.from({ length: 300 }, async () => {
      const one = await stranger();
      for (let i = 0; i < 30; i++) said.push((await one.ask("join_room", { room_code: randomBytes(4).toString("hex"), username: "X" })).body.code);
      one.drop();
    }));
    return `300 addresses, 30 guesses each: ${JSON.stringify(count(said))}`;
  },
  async "one address opens connections and rooms"() {
    const address = newAddress();
    const said = [];
    const held = [];
    for (let i = 0; i < 60; i++) await stranger(address).then((one) => held.push(one), (failure) => said.push(failure.message));
    for (const one of held) said.push((await one.ask("create_room", { username: "X" })).body.code ?? "room");
    held.forEach((one) => one.drop());
    return JSON.stringify(count(said));
  },
  async "messages that grow when unpacked"() {
    const bomb = gzipSync(Buffer.alloc(15 * 2 ** 20));
    const list = await Promise.all(Array.from({ length: 100 }, () => stranger()));
    const said = [];
    await Promise.all(list.map(async (one) => {
      for (let i = 0; i < 40; i++) {
        const answer = one.until("error", 2000).catch(() => undefined);
        one.frame(2, envelope("ping", bomb, true));
        said.push((await answer)?.body.code ?? "no answer");
      }
    }));
    list.forEach((one) => one.drop());
    return `4000 times 15 MB in ${bomb.length} bytes: ${JSON.stringify(count(said))}`;
  },
  async "large messages and endless ones"() {
    const list = await Promise.all(Array.from({ length: 200 }, () => stranger()));
    list.forEach((one, i) => {
      if (i % 2) return one.frame(2, Buffer.alloc(1_000_000));
      one.frame(2, Buffer.alloc(1000), false);
      for (let k = 0; k < 100; k++) one.frame(9, Buffer.alloc(100)), one.frame(0, Buffer.alloc(1000), false);
    });
    await wait(1000);
    return `200 connections, ${gone(list)} ended by the server`;
  },
  async "nonsense"() {
    const good = JSON.parse(readFileSync(new URL("../fixtures/fixtures.json", import.meta.url), "utf8")).messages.map((m) => Buffer.from(m.frame, "hex")).filter((frame) => frame.length < 10_000);
    const nested = envelope("sync_playback", Buffer.alloc(8000, 0x0b));
    let sent = 0;
    const list = [];
    await Promise.all(Array.from({ length: 150 }, async () => {
      const { host, guests, all } = await room(1);
      list.push(...all);
      for (let i = 0; i < 200; i++) {
        const one = [host, ...guests][i % 2];
        const bytes = Buffer.from(i % 50 === 0 ? nested : good[randomInt(good.length)]);
        for (let k = randomInt(4); k > 0; k--) bytes[randomInt(bytes.length)] = randomInt(256);
        one.frame(2, i % 7 ? bytes : bytes.subarray(0, randomInt(bytes.length)));
        sent++;
        if (i % 25 === 24) await wait(500);
      }
    }));
    await wait(300);
    const ended = gone(list);
    list.forEach((one) => one.drop());
    return `${sent} damaged or misplaced messages from 300 people, ${ended} connections ended`;
  },
  async "nobody reads"() {
    // Everything that costs memory at the same time: 300 rooms with the largest queue, and 1,100
    // guests who never read while their hosts send this queue again and again.
    const rooms = [];
    for (let at = 0; at < 295; at += 59) rooms.push(...(await Promise.all(Array.from({ length: 59 }, () => room(3)))));
    const guests = rooms.flatMap((one) => one.guests);
    guests.forEach((one) => one.socket.pause());
    const queues = rooms.map(largeQueue);
    let most = 0;
    for (let round = 0; round < 25; round++) {
      rooms.forEach(({ host }, i) => host.send("playback_action", { action: "change_track", track_info: madeUpSong(round), queue: queues[i], replace_queue: true }));
      await wait(1000);
      if (round % 4 === 3) most = Math.max(most, server.usage().residentMB);
    }
    // Reading shows who has been cut off.
    guests.forEach((one) => one.socket.resume());
    await wait(1500);
    const text = `${rooms.length} rooms, ${guests.length} guests who do not read: ${gone(guests)} cut off, ${gone(rooms.map((r) => r.host))} hosts cut off, at most ${Math.round(most)} MB`;
    rooms.forEach((one) => one.all.forEach((c) => c.drop()));
    return text;
  },
  async "guests press everything"() {
    const { host, guests } = await room(40);
    await host.ask("playback_action", { action: "change_track", track_info: madeUpSong(1) });
    await host.ask("room_settings", { settings: { guests_control: true } });
    // The host's connection is slow: it does not read for the whole time.
    host.socket.pause();
    const said = [];
    guests.forEach((one) => (one.onMessage = (m) => m.type === "error" && said.push(m.body.code)));
    for (let i = 0; i < 100; i++) {
      guests.forEach((one, g) => (i % 2 ? one.send("guest_action", { action: "seek", position: i }) : one.send("suggest_track", { track_info: madeUpSong(i * 100 + g) })));
      await wait(50);
    }
    host.socket.resume();
    const alive = await host.ask("ping", {}).then(() => "still leads", () => "was pushed out");
    [host, ...guests].forEach((one) => one.drop());
    return `40 guests, 4000 messages, a host who does not read: the host ${alive}; ${JSON.stringify(count(said))}`;
  },
  async "joining and leaving"() {
    const { host, code } = await room(0);
    host.onMessage = (m) => m.type === "join_request" && host.send("approve_join", { user_id: m.body.user_id });
    const sizes = [];
    let times = 0;
    for (let round = 0; round < 6; round++) {
      await Promise.all(Array.from({ length: 6 }, async () => {
        for (let i = 0; i < 20; i++) {
          const one = await stranger();
          const approved = one.until("join_approved").catch(() => undefined);
          one.send("join_room", { room_code: code, username: "Hello" });
          await approved;
          await one.ask("leave_room", {});
          one.drop();
          times++;
          await wait(150);
        }
      }));
      sizes.push(server.usage().privateMB.toFixed(1));
    }
    host.drop();
    return `${times} times; memory in MB: ${sizes.join(", ")}`;
  },
  async "other people's seats"() {
    const { token, host } = await room(1);
    const said = [];
    for (let i = 0; i < 25; i++) {
      const one = await stranger();
      const guess = Buffer.from(token);
      guess[randomInt(guess.length)] ^= 1;
      said.push((await one.ask("reconnect", { session_token: guess.toString() })).body.code);
      one.drop();
    }
    const alive = (await host.ask("ping", {})).type;
    return `25 tokens with one wrong character: ${JSON.stringify(count(said))}; the owner's connection: ${alive}`;
  },
};

for (const [name, attack] of Object.entries(attacks)) {
  if (wanted.length && !wanted.includes(name)) continue;
  server = await new LocalServer(program).start();
  const { host, guests: [guest], code } = await room(1);
  await host.ask("playback_action", { action: "change_track", track_info: madeUpSong(0) });
  const before = server.usage();
  let slowest = 0;
  let asked = 0;
  let over = false;
  const bystander = (async () => {
    while (!over) {
      const began = performance.now();
      const heard = guest.until("sync_playback", 20_000);
      host.send("playback_action", { action: "seek", position: ++asked });
      await heard;
      slowest = Math.max(slowest, performance.now() - began);
      await wait(100);
    }
  })();
  const began = performance.now();
  const outcome = await attack().catch((failure) => `STOPPED: ${failure.stack}`);
  over = true;
  const noticed = await bystander.then(() => "", (failure) => ` LOST: ${failure.message}`);
  await wait(500);
  const after = server.usage();
  // Afterwards a new person must still get in.
  const late = await stranger().then((one) => one.ask("join_room", { room_code: code, username: "Late" })).then((m) => m.type, (failure) => failure.message);
  console.log(`${name}\n   ${outcome}\n   ${((performance.now() - began) / 1000).toFixed(0)} s, processor ${(after.cpuSeconds - before.cpuSeconds).toFixed(1)} s, memory ${before.residentMB.toFixed(0)} -> ${after.residentMB.toFixed(0)} MB; the other room: slowest of ${asked} answers ${slowest.toFixed(0)} ms${noticed}; a newcomer: ${late}`);
  if (/room_code|Guest|172\./.test(server.log)) console.log("   THE LOG HOLDS NAMES OR ADDRESSES");
  results.push(server.process.exitCode);
  await server.stop();
}
if (results.some((code) => code !== null)) console.log("THE SERVER ENDED BY ITSELF");
process.exit(0);
