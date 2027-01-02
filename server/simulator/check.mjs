// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

// Walks through PROTOCOL.md with a server of its own and compares every answer and every order:
//   node simulator/check.mjs <program>
// Takes about 35 seconds, because a host has to be away for 30 of them.
import { Connection, FEATURES, wait } from "./connection.mjs";
import { LocalServer } from "./local.mjs";
import { madeUpSong } from "./person.mjs";
import { stateHash } from "./rules.mjs";

const server = await new LocalServer(process.argv[2]).start();
let addresses = 0;
let passed = 0;
const problems = [];

/** A connection that notes everything it gets. */
class Witness extends Connection {
  notes = [];
  constructor(more = {}) {
    super({ url: server.url, address: `10.1.${addresses >> 8}.${addresses++ & 255}`, onMessage: (m) => this.notes.push(m), ...more });
  }
  /** What has arrived since the last time. The answer to nonsense comes after everything before it. */
  async heard() {
    if (this.isOpen) {
      const id = this.send("nonsense", {}, 999_999);
      await this.until((m) => m.request_id === id);
    }
    return this.notes.splice(0).filter((m) => m.request_id !== 999_999 && m.type !== "pong");
  }
}
const short = ({ type, body }) => type + (body.action ? `:${body.action}` : "") + (body.code ? `(${body.code})` : "") + (body.temporary ? "(temporary)" : "");
async function enter(hello, more) {
  const one = await new Witness(more).open();
  one.features = (await one.hello(hello)).body;
  one.notes.length = 0;
  return one;
}
async function makeRoom(guests = 1, hello = []) {
  const host = await enter(hello[0]);
  const made = await host.ask("create_room", { username: "Host" });
  Object.assign(host, { id: made.body.user_id, token: made.body.session_token, code: made.body.room_code });
  const room = { host, guests: [], everyone: [host], sequence: 0 };
  for (let i = 0; i < guests; i++) room.guests.push(await joinRoom(room, `Guest ${i + 1}`, await enter(hello[i + 1])));
  for (const one of room.everyone) await one.heard();
  return room;
}
async function joinRoom(room, username, guest) {
  await guest.ask("join_room", { room_code: room.host.code, username });
  const { body } = await room.host.ask("approve_join", { user_id: (await requestOf(room.host, username)).user_id }).then(() => guest.notes.find((m) => m.type === "join_approved") ?? guest.until("join_approved"));
  Object.assign(guest, { id: body.user_id, token: body.session_token, state: body.state });
  room.everyone.push(guest);
  return guest;
}
async function requestOf(host, username) {
  await host.heard().then((notes) => host.notes.unshift(...notes));
  return host.notes.find((m) => m.type === "join_request" && m.body.username === username).body;
}
function same(what, is, should) {
  const [a, b] = [is, should].map((x) => (typeof x === "string" ? x : JSON.stringify(x)));
  if (a === b) passed++;
  else problems.push(`${what}\n    is     ${a}\n    should ${b}`);
}
/** One request, and what everybody hears because of it. `answer` is the last message to the sender. */
async function step(what, room, sender, type, body, expected) {
  const last = await sender.ask(type, body);
  for (const [index, should] of expected.entries()) {
    if (should === null) continue;
    const notes = await room.everyone[index].heard();
    same(`${what}, person ${index}`, notes.map(short).join(" "), should);
    const others = room.everyone[index] !== sender;
    if (others) same(`${what}, numbers for person ${index}`, notes.every((m) => m.request_id === 0), true);
  }
  return last;
}
const refused = async (what, one, type, body, code) => {
  const answer = await one.ask(type, body);
  same(what, short(answer), `error(${code})`);
  return answer.body;
};
const song = madeUpSong(1);
const queue = [2, 3, 4].map((n) => madeUpSong(n));

const chapters = {
  async hello() {
    const phone = await enter();
    same("features", phone.features.features, FEATURES);
    same("may lead", phone.features.can_host, true);
    await refused("hello twice", phone, "client_capabilities", { supports_protobuf: true }, "capabilities_already_set");
    const tv = await enter({ guest_only: true });
    same("a television does not lead", tv.features.can_host, undefined);
    await refused("a television makes no room", tv, "create_room", { username: "TV" }, "host_not_allowed");
    const old = await new Witness().open();
    await refused("hello without protobuf", old, "client_capabilities", {}, "unsupported_client");
    const plain = await new Witness().open();
    same("a room without a hello", short(await plain.ask("create_room", { username: "Old" })), "room_created");
    await refused("hello too late", plain, "client_capabilities", { supports_protobuf: true }, "capabilities_too_late");
    await refused("unknown type", phone, "nonsense", {}, "unknown_message_type");
    phone.frame(2, Buffer.from([0xff, 0xff]));
    same("damaged bytes", short(await phone.until("error")), "error(invalid_message)");
    const origins = [["https://xpui.app.spotify.com", 101], [`http://127.0.0.1:${server.port}`, 101], ["https://example.org", 403], ["null", 403]];
    for (const [origin, status] of origins)
      same(`origin ${origin}`, await new Witness({ origin }).open().then(() => 101, (failure) => failure.status), status);
  },
  async joining() {
    const host = await enter();
    for (const [name, code] of [["", "missing_username"], ["\u200b \u202e", "invalid_username"]]) await refused(`name ${escape(name)}`, host, "create_room", { username: name }, code);
    await host.heard();
    await host.ask("create_room", { username: "Host" });
    const [made] = await host.heard();
    same("made", Object.keys(made.body), ["room_code", "user_id", "session_token"]);
    same("code", /^[0-9A-HJ-NP-Z]{8}$/.test(made.body.room_code), true);
    await refused("second room", host, "create_room", { username: "Host" }, "already_in_room");
    await host.heard();
    const room = { host, everyone: [host] };
    const guest = await enter();
    room.everyone.push(guest);
    await refused("no code", guest, "join_room", { username: "Ben" }, "missing_room_code");
    await refused("strange code", guest, "join_room", { username: "Ben", room_code: "\u200b" }, "invalid_room_code");
    await refused("wrong code", guest, "join_room", { username: "Ben", room_code: "AAAAAAAA" }, "room_not_found");
    await guest.heard();
    const ask = { room_code: made.body.room_code.toLowerCase(), username: "Ben" };
    await step("asks", room, guest, "join_room", ask, ["join_request", "ack"]);
    await refused("asks twice", guest, "join_room", ask, "already_pending");
    await step("cancels", room, guest, "leave_room", {}, [null, null]);
    same("the host hears nothing of it", (await host.heard()).length, 0);
    await guest.heard();
    await guest.ask("join_room", ask);
    const [request] = await host.heard();
    await guest.heard();
    await step("declined", room, host, "reject_join", { user_id: request.body.user_id }, ["ack", "join_rejected(declined)"]);
    await refused("answered already", host, "approve_join", { user_id: request.body.user_id }, "join_request_not_found");
    await host.heard();
    await guest.ask("join_room", ask);
    const [again] = await host.heard();
    await guest.heard();
    await step("accepted", room, host, "approve_join", { user_id: again.body.user_id }, ["user_joined ack", null]);
    const [approved] = await guest.heard();
    same("approved", Object.keys(approved.body), ["room_code", "user_id", "session_token", "state"]);
    same("people", approved.body.state.users.map((u) => [u.username, !!u.is_host, u.is_connected]), [["Host", true, true], ["Ben", false, true]]);
    for (const [type, body] of [["playback_action", { action: "play" }], ["approve_join", { user_id: "x" }], ["kick_user", { user_id: made.body.user_id }], ["room_settings", { settings: {} }], ["leave_room", { end_for_all: true }], ["transfer_host", { new_host_id: approved.body.user_id }], ["approve_suggestion", { suggestion_id: "x" }]])
      await refused(`a guest sends ${type}`, guest, type, body, "not_host");
  },
  async playing() {
    const room = await makeRoom(1);
    const { host, guests: [guest] } = room;
    const act = (what, action, body, expected) => step(what, room, host, "playback_action", { action, host_sequence: ++room.sequence, ...body }, expected);
    await refused("play without a song", host, "playback_action", { action: "play", host_sequence: ++room.sequence }, "no_track");
    await host.heard();
    await act("new song", "change_track", { track_info: song, queue, queue_title: "Mine", replace_queue: true }, ["sync_playback:change_track ack", null]);
    const [change] = await guest.heard();
    same("who caused it", change.body.origin_user_id, host.id);
    same("the whole queue", change.body.queue.map((s) => s.id), queue.map((s) => s.id));
    await act("play", "play", { track_id: song.id, position: 5000 }, ["sync_playback:play ack", "sync_playback:play"]);
    await step("the guest is ready", room, guest, "buffer_ready", { track_id: song.id, track_revision: change.body.revision }, ["", "sync_playback:seek sync_playback:play buffer_complete"]);
    await step("the host is ready", room, host, "buffer_ready", { track_id: song.id }, ["buffer_complete", ""]);
    await act("pause", "pause", { track_id: song.id, position: 6000 }, ["sync_playback:pause ack", "sync_playback:pause"]);
    await act("seek", "seek", { track_id: song.id, position: 1 }, ["sync_playback:seek ack", "sync_playback:seek"]);
    await act("add", "queue_add", { track_info: madeUpSong(5) }, ["sync_playback:queue_add ack", "sync_playback:queue_add"]);
    await refused("add again", host, "playback_action", { action: "queue_add", track_info: madeUpSong(5), host_sequence: ++room.sequence }, "duplicate_track");
    await host.heard();
    await act("remove", "queue_remove", { track_id: queue[0].id }, ["sync_playback:queue_remove ack", null]);
    same("two are left and the new one", (await guest.heard())[0].body.queue.length, 3);
    await act("details", "update_track", { track_info: { ...song, isrc: "GBAYE0601498" } }, ["sync_playback:update_track ack", "sync_playback:update_track"]);
    await refused("wrong song", host, "playback_action", { action: "play", track_id: "x", host_sequence: ++room.sequence }, "stale_track");
    await refused("late report", host, "playback_action", { action: "play", track_id: song.id, host_sequence: 1 }, "stale_action");
    await refused("no action", host, "playback_action", { host_sequence: ++room.sequence }, "missing_action");
    await refused("strange action", host, "playback_action", { action: "dance", host_sequence: ++room.sequence }, "unknown_action");
    await refused("negative position", host, "playback_action", { action: "seek", track_id: song.id, position: -1, host_sequence: ++room.sequence }, "invalid_position");
    await host.heard();
    await act("empty", "queue_clear", {}, ["sync_playback:queue_clear ack", "sync_playback:queue_clear"]);
    await act("queue", "sync_queue", { queue: [...queue, { title: "no id" }] }, ["sync_playback:sync_queue ack", null]);
    same("a song without an id is left out", (await guest.heard())[0].body.queue.length, 3);
    await step("state", room, guest, "request_sync", {}, ["", "sync_state"]);
    const { retry_after_ms } = await refused("state again", guest, "request_sync", {}, "sync_rate_limited");
    same("how long to wait", retry_after_ms > 0 && retry_after_ms <= 5000, true);
    guest.send("ping", { client_time: 5, sequence: 9, has_state_hash: true, state_hash: stateHash(song.id, queue.map((s) => s.id)) });
    const pong = await guest.until("pong");
    same("pong", [pong.body.client_time, pong.body.sequence, pong.body.state_mismatch], [5, 9, undefined]);
    guest.send("ping", { has_state_hash: true, state_hash: 1 });
    same("other queue", (await guest.until("pong")).body.state_mismatch, true);
  },
  async wishes() {
    const room = await makeRoom(2);
    const { host, guests: [ben, cleo] } = room;
    await host.ask("playback_action", { action: "change_track", track_info: song, queue, host_sequence: 1 });
    for (const one of room.everyone) await one.heard();
    await step("asks for a song", room, ben, "suggest_track", { track_info: madeUpSong(7) }, [null, "suggestion_submitted", ""]);
    const [wish] = await host.heard();
    same("who asked", [wish.type, wish.body.from_username, wish.body.track_info.suggested_by, wish.body.track_info.added_by], ["suggestion_received", "Guest 1", "Guest 1", ben.id]);
    const twice = await ben.ask("suggest_track", { track_info: madeUpSong(7) });
    same("twice is once", twice.body.suggestion_id, wish.body.suggestion_id);
    await ben.heard();
    await step("placed", room, host, "playback_action", { action: "sync_queue", queue: [wish.body.track_info, ...queue], host_sequence: 2 }, ["sync_playback:sync_queue ack", "sync_playback:sync_queue", null]);
    same("everyone sees whose it is", (await cleo.heard())[0].body.queue[0].added_by, ben.id);
    await step("accepted", room, host, "approve_suggestion", { suggestion_id: wish.body.suggestion_id, placed: true }, ["ack", "suggestion_approved", ""]);
    await refused("answered already", host, "approve_suggestion", { suggestion_id: wish.body.suggestion_id }, "suggestion_not_found");
    await host.heard();
    await cleo.ask("suggest_track", { track_info: madeUpSong(8) });
    const [second] = await host.heard();
    await cleo.heard();
    await step("placed by the server", room, host, "approve_suggestion", { suggestion_id: second.body.suggestion_id }, ["sync_playback:queue_add ack", "sync_playback:queue_add", "sync_playback:queue_add suggestion_approved"]);
    await cleo.ask("suggest_track", { track_info: madeUpSong(9) });
    const [third] = await host.heard();
    await cleo.heard();
    await step("declined", room, host, "reject_suggestion", { suggestion_id: third.body.suggestion_id }, ["ack", "", "suggestion_rejected"]);

    await refused("not allowed", cleo, "guest_action", { action: "next", track_id: song.id }, "not_allowed");
    await cleo.heard();
    await step("removes the own song", room, ben, "guest_action", { action: "remove", track_id: madeUpSong(7).id }, ["guest_action:remove", "ack", ""]);
    await refused("not somebody else's", cleo, "guest_action", { action: "remove", track_id: madeUpSong(7).id }, "not_allowed");
    await cleo.heard();
    await step("allows it", room, host, "room_settings", { settings: { guests_control: true } }, ["room_settings ack", "room_settings", "room_settings"]);
    await step("presses", room, cleo, "guest_action", { action: "next", track_id: song.id, user_id: host.id, username: "Host" }, [null, "", "ack"]);
    const [press] = await host.heard();
    same("who pressed", [press.body.user_id, press.body.username], [cleo.id, "Guest 2"]);
    await refused("pressed too late", cleo, "guest_action", { action: "next", track_id: "x:old" }, "stale_track");
    await refused("the host uses the guests' way", host, "guest_action", { action: "next" }, "not_guest");
    const old = await makeRoom(1, [{ features: FEATURES.filter((f) => f !== "guest_actions" && f !== "room_settings") }]);
    await step("settings go only to apps that know them", old, old.host, "room_settings", { settings: { guests_control: true } }, ["ack", "room_settings"]);
    await refused("the host's app cannot do it", old.guests[0], "guest_action", { action: "next" }, "not_supported");
    const quiet = await enter({ features: [] });
    await quiet.ask("create_room", { username: "Quiet" });
    quiet.send("playback_action", { action: "queue_clear" });
    same("no ack without the feature", (await quiet.heard()).map(short).join(" "), "room_created sync_playback:queue_clear");
  },
  async leaving() {
    const room = await makeRoom(3);
    const { host, guests: [a, b, c] } = room;
    await step("a guest leaves", room, a, "leave_room", {}, ["user_left", "ack", "user_left", "user_left"]);
    await step("a guest is removed", room, host, "kick_user", { user_id: b.id }, ["user_left ack", null, "kicked(removed)", "user_left"]);
    const back = await new Witness({ address: b.address }).open();
    await back.hello();
    await refused("their token is worthless", back, "reconnect", { session_token: b.token }, "session_not_found");
    await back.ask("join_room", { room_code: host.code, username: "Again" });
    const [request] = await host.heard();
    same("marked", [request.body.username, request.body.removed_before], ["Again", true]);
    await refused("removes themselves", host, "kick_user", { user_id: host.id }, "cannot_kick_self");
    await host.heard();
    await step("hands over", room, host, "transfer_host", { new_host_id: c.id }, ["host_changed ack", null, null, "host_changed join_request"]);
    await refused("no longer host", host, "playback_action", { action: "play" }, "not_host");
    await host.heard();
    const before = room.everyone;
    room.everyone = [host, c, back];
    await step("ends", room, c, "leave_room", { end_for_all: true }, ["kicked(ended)", "kicked(ended) ack", null]);
    same("whoever waited hears it", (await back.heard()).map(short).at(-1), "join_rejected(ended)");
    await refused("the room is gone", host, "join_room", { room_code: before[0].code, username: "X" }, "room_not_found");

    const second = await makeRoom(1);
    await step("the host leaves", second, second.host, "leave_room", {}, ["ack", "user_left host_changed"]);
    const third = await makeRoom(1, [{}, { guest_only: true }]);
    await step("nobody left who can lead", third, third.host, "leave_room", {}, ["ack", "user_left kicked(closed)"]);
  },
  async losing() {
    const room = await makeRoom(2);
    const { host, guests: [a, b] } = room;
    await host.ask("playback_action", { action: "change_track", track_info: song, queue, host_sequence: 9 });
    await host.ask("room_settings", { settings: { open_door: true } });
    for (const one of room.everyone) await one.heard();
    const come = async (token) => {
      const one = await enter();
      one.answer = (await one.ask("reconnect", { session_token: token })).body;
      await one.heard();
      return one;
    };
    const second = await come(a.token);
    await wait(50);
    same("the older connection of a seat", [a.closeCode, a.closeReason], [4001, "replaced"]);
    same("others see", (await b.heard()).map(short).join(" "), "user_disconnected user_reconnected");
    same("everything is there", [second.answer.state.current_track.id, second.answer.state.queue.length, second.answer.state.settings.open_door, !!second.answer.is_host], [song.id, 3, true, false]);
    host.drop();
    await b.until("user_disconnected");
    const changed = await b.until("host_changed", 40_000);
    same("somebody leads for now", [changed.body.temporary, [second.answer.user_id, b.id].includes(changed.body.new_host_id)], [true, true]);
    const leader = changed.body.new_host_id === b.id ? b : second;
    for (const [type, body] of [["transfer_host", { new_host_id: host.id }], ["room_settings", { settings: {} }], ["leave_room", { end_for_all: true }], ["kick_user", { user_id: host.id }]])
      await refused(`the temporary host sends ${type}`, leader, type, body, "temporary_host");
    same("the temporary host reports", short(await leader.ask("playback_action", { action: "seek", track_id: song.id, position: 7, host_sequence: 1 })), "ack");
    await b.heard();
    const returned = await come(host.token);
    same("the owner leads again", returned.answer.is_host, true);
    same("others see that", (await b.heard()).map(short).join(" "), "user_reconnected host_changed");
    same("the reports start again at 1", short(await returned.ask("playback_action", { action: "seek", track_id: song.id, position: 8, host_sequence: 1 })), "ack");
  },
};
await Promise.all(Object.entries(chapters).map(([name, run]) => run().catch((failure) => problems.push(`${name}: ${failure.stack}`))));
for (const text of ["Guest 1", "Host", "10.1."]) same(`the log holds no "${text}"`, server.log.includes(text), false);
await server.stop();
problems.forEach((problem) => console.log("DIFFERENT " + problem));
console.log(`${passed} as described, ${problems.length} different`);
process.exit(problems.length ? 1 : 0);
