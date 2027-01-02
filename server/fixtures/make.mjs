// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

// Writes fixtures.json, the examples that the server, the phone and the desktop use as tests.
// Every message is encoded twice, by simulator/wire.mjs and by Google's protoc, and the bytes must
// be equal:  PROTOC=protoc node fixtures/make.mjs [--check]
import { execFile } from "node:child_process";
import { readFileSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { gzipSync } from "node:zlib";
import { MESSAGES, decode, encode, pack, payloadOf, unpack } from "../simulator/wire.mjs";
import { cleanName, cleanText, pictureAllowed, songCost, stateHash } from "../simulator/rules.mjs";

const file = new URL("fixtures.json", import.meta.url);
const protoDir = fileURLToPath(new URL("../proto", import.meta.url));
const hex = (bytes) => Buffer.from(bytes).toString("hex");

const A = "spotify:track:4cOdK2wGLETKBW3PvgPWqT";
const B = "spotify:track:7GhIk7Il098yCjg4BQjzvb";
const X = "x:3f1c9a5be27d40c86f0e1d2c3b4a5968";
const ANNA = "user_0123456789abcdef";
const BO = "user_fedcba9876543210";
const SUGGESTION = "sug_00112233445566aa";
const TOKEN = "5a".repeat(32);
const SOUND = "c3".repeat(32);
const CODE = "K7QM2XWP";
const T = 1798632000000;
const picture = (n) => "https://i.scdn.co/image/ab67616d0000b273" + n.toString(16).padStart(24, "0");
const song = { id: A, title: "Never Gonna Give You Up", artist: "Rick Astley", album: "Whenever You Need Somebody", duration: 213573, thumbnail: picture(1), isrc: "GBARL9300135", explicit: 1 };
const added = { id: X, title: "雪の華 (Live) 😀", artist: "中島美嘉", duration: 345000, suggested_by: "Bo", added_by: BO };
const second = { ...song, id: A + "#2" };
const users = [{ user_id: ANNA, username: "Anna", is_host: true, is_connected: true, picture: picture(7) }, { user_id: BO, username: "Bo" }];
const sounds = [{ track_id: A, sound_id: SOUND, size: 31457283, mime: "audio/flac" }, { track_id: B }];
const room = { room_code: CODE, host_id: ANNA, users, current_track: song, is_playing: true, position: 61250, last_update: T, volume: 1, queue: [added, second], revision: 9, queue_title: "Liked Songs", settings: { guests_control: true }, sounds };
const FEATURES = ["request_id", "origin_tag", "drift_report", "desync_canary", "server_restarting", "suggestion_ack", "replace_queue", "host_sequence", "track_revision", "update_track", "guest_actions", "room_settings", "end_room", "sound", "room_preview"];
const manySongs = Array.from({ length: 200 }, (_, i) => ({ id: "spotify:track:" + String(i).padStart(22, "0"), title: `A song with a usual title ${i}`, artist: "Some Artist, Another Artist", album: "An album with a usual name", duration: 200000 + i, thumbnail: picture(i), isrc: "USRC1" + String(1700000 + i), explicit: i % 3 }));
const manyUsers = Array.from({ length: 100 }, (_, i) => ({ user_id: "user_" + i.toString(16).padStart(16, "0"), username: `${"Ж".repeat(27)}${String(i).padStart(3, "0")}`, is_host: i === 0, is_connected: i % 2 === 0 }));

const both = "both", app = "app", server = "server";
// name, sender, type, body, request_id
const LIST = [
  ["say what the app can do", app, "client_capabilities", { supports_protobuf: true, supports_compression: true, client_version: "spotishit 2.4.0", features: FEATURES, protocol: 1 }, 1],
  ["say it on a television", app, "client_capabilities", { supports_protobuf: true, client_version: "spotishit-tv 2.4.0", features: ["request_id"], protocol: 1, guest_only: true }, 1],
  ["what the server can do", server, "server_capabilities", { supports_protobuf: true, supports_compression: true, server_version: "2", features: FEATURES, can_host: true }, 1],
  ["make a room", app, "create_room", { username: "Anna", picture: picture(7) }, 2],
  ["the room is made", server, "room_created", { room_code: CODE, user_id: ANNA, session_token: TOKEN }, 2],
  ["whose room is this?", app, "preview_room", { room_code: CODE }, 38],
  ["it is hers", server, "room_preview", { room_code: CODE, host_name: "Anna", host_picture: picture(7), people: 2 }, 38],
  ["ask to join", app, "join_room", { room_code: CODE, username: "Bo", picture: picture(8) }, 3],
  ["done", server, "ack", {}, 3],
  ["somebody asks to join", server, "join_request", { user_id: BO, username: "Bo", picture: picture(8) }, 0],
  ["somebody who was removed asks again", server, "join_request", { user_id: BO, username: "Bo", removed_before: true }, 0],
  ["accept", app, "approve_join", { user_id: BO }, 4],
  ["decline", app, "reject_join", { user_id: BO }, 5],
  ["accepted, with the room", server, "join_approved", { room_code: CODE, user_id: BO, session_token: TOKEN, state: room }, 0],
  ["accepted into a new room without songs", server, "join_approved", { room_code: CODE, user_id: BO, session_token: TOKEN, state: { room_code: CODE, host_id: ANNA, users, last_update: T, volume: 1, settings: {} } }, 0],
  ["declined", server, "join_rejected", { reason: "Join request rejected by host", code: "declined" }, 0],
  ["somebody has joined", server, "user_joined", { user_id: BO, username: "Bo", picture: picture(8) }, 0],
  ["host: new song and queue", app, "playback_action", { action: "change_track", track_id: A, track_info: song, queue: [added, second], queue_title: "Liked Songs", replace_queue: true, host_sequence: 1 }, 6],
  ["host: plays", app, "playback_action", { action: "play", track_id: A, position: 61250, captured_at_server_time: T, host_sequence: 7 }, 7],
  ["host: paused", app, "playback_action", { action: "pause", track_id: A, position: 61250, captured_at_server_time: T, host_sequence: 8 }, 8],
  ["host: another position", app, "playback_action", { action: "seek", track_id: A, position: 1000, captured_at_server_time: T, host_sequence: 9 }, 9],
  ["host: whole queue", app, "playback_action", { action: "sync_queue", queue: [second, added], queue_title: "Liked Songs", host_sequence: 10 }, 10],
  ["host: one song next", app, "playback_action", { action: "queue_add", track_info: added, insert_next: true, host_sequence: 11 }, 11],
  ["host: without one song", app, "playback_action", { action: "queue_remove", track_id: second.id, host_sequence: 12 }, 12],
  ["host: empty queue", app, "playback_action", { action: "queue_clear", host_sequence: 13 }, 13],
  ["host: better details of the current song", app, "playback_action", { action: "update_track", track_id: A, track_info: song, host_sequence: 14 }, 14],
  ["host: volume (not used by Spotishit)", app, "playback_action", { action: "set_volume", volume: 0.1 }, 15],
  ["the room has a new song", server, "sync_playback", { action: "change_track", track_id: A, track_info: song, queue: [added, second], queue_title: "Liked Songs", volume: 1, server_time: T, revision: 8, replace_queue: true, origin_user_id: ANNA }, 0],
  ["the room plays", server, "sync_playback", { action: "play", track_id: A, position: 61290, queue_title: "Liked Songs", volume: 1, server_time: T + 40, revision: 9, origin_user_id: ANNA }, 0],
  ["ready to play", app, "buffer_ready", { track_id: A, track_revision: 8 }, 16],
  ["the current song is right", server, "buffer_complete", { track_id: A }, 16],
  ["never sent by this server", server, "buffer_wait", { track_id: A, waiting_for: [BO] }, 0],
  ["short ping", app, "ping", { client_time: 5000, sequence: 3 }, 0],
  ["ping of a guest", app, "ping", { client_time: 5000, sequence: 4, has_position: true, track_id: A, position: 61500, position_captured_at_server_time: T + 230, has_state_hash: true, state_hash: stateHash(A, [X, second.id]) }, 17],
  ["answer to the ping", server, "pong", { client_time: 5000, server_receive_time: T + 250, server_send_time: T + 251, sequence: 4, drift_valid: true, drift_ms: -20 }, 17],
  ["the queue of the app is wrong", server, "pong", { client_time: 5000, server_receive_time: T, server_send_time: T, sequence: 5, state_mismatch: true }, 18],
  ["ask for the whole state", app, "request_sync", {}, 19],
  ["the whole state", server, "sync_state", { current_track: song, is_playing: true, position: 61250, last_update: T, queue: [added, second], volume: 1, revision: 9, queue_title: "Liked Songs" }, 19],
  ["add a song", app, "suggest_track", { track_info: { id: X, title: added.title, artist: added.artist, duration: added.duration } }, 20],
  ["the song waits for the host", server, "suggestion_submitted", { suggestion_id: SUGGESTION, track_info: added }, 20],
  ["host: somebody adds a song", server, "suggestion_received", { suggestion_id: SUGGESTION, from_user_id: BO, from_username: "Bo", track_info: added }, 0],
  ["host: it is in the queue already", app, "approve_suggestion", { suggestion_id: SUGGESTION, placed: true }, 21],
  ["host: the server puts it next", app, "approve_suggestion", { suggestion_id: SUGGESTION }, 22],
  ["host: not this song", app, "reject_suggestion", { suggestion_id: SUGGESTION }, 23],
  ["your song was added", server, "suggestion_approved", { suggestion_id: SUGGESTION, track_info: added }, 0],
  ["your song was not added", server, "suggestion_rejected", { suggestion_id: SUGGESTION }, 0],
  ["host: guests may control", app, "room_settings", { settings: { guests_control: true } }, 24],
  ["both settings on", server, "room_settings", { settings: { guests_control: true, open_door: true } }, 0],
  ["both settings off", both, "room_settings", { settings: {} }, 25],
  ["guest: pause", app, "guest_action", { action: "pause", track_id: A }, 26],
  ["guest: another position", app, "guest_action", { action: "seek", track_id: A, position: 90000 }, 27],
  ["guest: next song", app, "guest_action", { action: "next", track_id: A }, 28],
  ["guest: move before another song", app, "guest_action", { action: "move", track_id: B, before_id: A + "#2" }, 29],
  ["guest: move to the end", app, "guest_action", { action: "move", track_id: B }, 30],
  ["guest: remove my song", app, "guest_action", { action: "remove", track_id: X }, 31],
  ["host: a guest wants to remove a song", server, "guest_action", { action: "remove", track_id: X, user_id: BO, username: "Bo" }, 0],
  ["host: this is the file", app, "offer_sound", { track_id: A, size: 31457283, mime: "audio/flac" }, 36],
  ["host: this one cannot be shared", app, "offer_sound", { track_id: B }, 37],
  ["the key for its pieces", server, "sound_offered", { track_id: A, sound_id: SOUND, key: TOKEN }, 36],
  ["what is shared", server, "sounds", { sounds }, 0],
  ["nothing is shared any more", server, "sounds", {}, 0],
  ["hand the room over", app, "transfer_host", { new_host_id: BO }, 32],
  ["another host", server, "host_changed", { new_host_id: BO, new_host_name: "Bo" }, 0],
  ["another host until the first returns", server, "host_changed", { new_host_id: BO, new_host_name: "Bo", temporary: true }, 0],
  ["remove somebody", app, "kick_user", { user_id: BO }, 33],
  ["you were removed", server, "kicked", { reason: "You have been kicked from the room", code: "removed" }, 0],
  ["the host has ended the room", server, "kicked", { reason: "The host has ended the room", code: "ended" }, 0],
  ["somebody has left", server, "user_left", { user_id: BO, username: "Bo" }, 0],
  ["somebody has lost the connection", server, "user_disconnected", { user_id: BO, username: "Bo" }, 0],
  ["return to the room", app, "reconnect", { session_token: TOKEN }, 34],
  ["back in the room", server, "reconnected", { room_code: CODE, user_id: BO, state: { ...room, host_id: BO, owner_id: ANNA }, is_host: true }, 34],
  ["somebody is back", server, "user_reconnected", { user_id: BO, username: "Bo" }, 0],
  ["the server starts again", server, "server_restarting", { eta_ms: 5000, reason: "Server restarting" }, 0],
  ["leave", app, "leave_room", {}, 35],
  ["end the room for everyone", app, "leave_room", { end_for_all: true }, 36],
  ["an error", server, "error", { code: "room_not_found", message: "Room not found" }, 37],
  ["an error that passes", server, "error", { code: "too_many_codes", message: "Too many wrong codes", retry_after_ms: 540000 }, 38],
  // The edges of the format.
  ["empty payload", app, "ping", {}, 0],
  ["largest and smallest numbers", app, "ping", { client_time: "9223372036854775807", sequence: "18446744073709551615", position: -1, position_captured_at_server_time: "-9223372036854775808", state_hash: 4294967295 }, "18446744073709551615"],
  ["largest: the usual 200 songs", app, "playback_action", { action: "sync_queue", queue: manySongs, queue_title: "Liked Songs", host_sequence: 15 }, 39],
  ["largest: a room with 100 people", server, "join_approved", { room_code: CODE, user_id: manyUsers[99].user_id, session_token: TOKEN, state: { ...room, host_id: manyUsers[0].user_id, users: manyUsers } }, 0],
];

/** The body in protoc's text format, written without wire.mjs's encoder. */
function asText(message, body, indent = "") {
  const fields = Object.fromEntries(Object.values(MESSAGES[message]).map((field) => [field.name, field.kind]));
  return Object.entries(body).flatMap(([name, value]) => [value].flat().map((one) => {
    if (!fields[name]) throw Error(`${message} has no field ${name}`);
    if (MESSAGES[fields[name]]) return `${indent}${name} {\n${asText(fields[name], one, indent + " ")}${indent}}\n`;
    return `${indent}${name}: ${fields[name] === "string" ? JSON.stringify(one) : one}\n`;
  })).join("");
}
const protoc = (message, input) => new Promise((done, fail) => {
  const child = execFile(process.env.PROTOC ?? "protoc", [`-I${protoDir}`, `--encode=listentogether.${message}`, "listentogether.proto"], { encoding: "buffer", maxBuffer: 1e8 }, (error, out) => (error ? fail(error) : done(out)));
  child.stdin.end(input);
});

const messages = [];
const check = async ([name, from, type, body, request_id]) => {
  const message = payloadOf(type);
  const frame = pack(type, body, request_id, false);
  const payload = message ? encode(message, body) : new Uint8Array();
  if (message && !(await protoc(message, asText(message, body))).equals(Buffer.from(payload))) throw Error(`${name}: payload differs from protoc`);
  const escaped = [...payload].map((byte) => "\\" + byte.toString(8).padStart(3, "0")).join("");
  const envelope = await protoc("Envelope", `type: "${type}"\npayload: "${escaped}"\nrequest_id: ${request_id}\n`);
  if (!envelope.equals(Buffer.from(frame))) throw Error(`${name}: frame differs from protoc`);
  const back = unpack(frame);
  if (message && hex(encode(message, back.body)) !== hex(payload)) throw Error(`${name}: does not survive a round trip`);
  return { name, from, type, message: message ?? null, request_id, json: back.body, frame: hex(frame) };
};
for (let i = 0; i < LIST.length; i += 4) messages.push(...(await Promise.all(LIST.slice(i, i + 4).map(check))));

const envelope = (fields) => hex(encode("Envelope", fields));
const ping = encode("PingPayload", { client_time: 5000, sequence: 3 });
const long = { reason: "wire".repeat(64), code: "declined" };
const zipped = gzipSync(encode("JoinRejectedPayload", long));
const damagedZip = Buffer.from(zipped);
damagedZip[damagedZip.length - 8] ^= 1;
const bytes = (...parts) => Buffer.concat(parts.map((part) => Buffer.from(part)));

const fixtures = {
  about: "Examples for Listen together. PROTOCOL.md explains them. Written by fixtures/make.mjs and compared with protoc; do not edit by hand.",
  messages,
  // Only for reading: another gzip program may write other bytes for the same content.
  compressed: [
    { name: "a compressed payload", type: "join_rejected", request_id: 77, json: long, frame: envelope({ type: "join_rejected", payload: zipped, compressed: true, request_id: 77 }) },
    { name: "compressed in two parts", type: "ping", request_id: 0, json: { client_time: 5000, sequence: 3 }, frame: envelope({ type: "ping", payload: bytes(gzipSync(ping.subarray(0, 3)), gzipSync(ping.subarray(3))), compressed: true }) },
  ],
  // Fields and types that a later version adds. A reader skips what it does not know.
  later: [
    { name: "unknown fields in the payload", type: "ping", request_id: 0, json: { client_time: 5000, sequence: 3 }, frame: envelope({ type: "ping", payload: bytes([0x9a, 0x3f, 3, 1, 2, 3, 0xa0, 0x3f, 5, 0xad, 0x3f, 1, 2, 3, 4, 0xb1, 0x3f, 1, 2, 3, 4, 5, 6, 7, 8], ping) }) },
    { name: "unknown field in the envelope", type: "ping", request_id: 0, json: { client_time: 5000, sequence: 3 }, frame: envelope({ type: "ping", payload: ping }) + "a2060161" },
    { name: "the last of two values counts", type: "ping", request_id: 0, json: { client_time: 5000, sequence: 9 }, frame: envelope({ type: "ping", payload: bytes(ping, [0x10, 9]) }) },
  ],
  // A reader refuses these without ending. "part" says which half is damaged.
  damaged: [
    { name: "cut off in the envelope", part: "envelope", frame: envelope({ type: "ping", payload: ping }).slice(0, -2) },
    { name: "a length beyond the end", part: "envelope", frame: "0aff" + "01" },
    { name: "a number that never ends", part: "envelope", frame: "20" + "ff".repeat(11) },
    { name: "field number 0", part: "envelope", frame: "0001" },
    { name: "text that is not UTF-8", part: "envelope", frame: "0a01ff" },
    { name: "compressed without content", part: "gzip", frame: envelope({ type: "ping", compressed: true }) },
    { name: "compressed with a wrong check sum", part: "gzip", frame: envelope({ type: "join_rejected", payload: damagedZip, compressed: true }) },
    { name: "compressed and cut off", part: "gzip", frame: envelope({ type: "join_rejected", payload: zipped.subarray(0, -1), compressed: true }) },
    { name: "cut off in the payload", part: "payload", frame: envelope({ type: "ping", payload: ping.subarray(0, 2) }) },
  ],
  names: [
    "Anna", "  Anna  ", "An\u202Ena\n\u200B", "a\nb\tc", "\u0000\u0001 ", "\u3164\u2800\u200d\ufe0f", "Ｂｏ\u3000Ｌｉ", "Zoe\u0308", "a" + "\u0301".repeat(9) + "b", "ก" + "\u0e47".repeat(9), "شَّّّْ",
    "نمی\u200cخواهم", "Anna\u200d", "A\u200dnna", "क्\u200dष", "👩\u200d👩\u200d👧", "❤\ufe0f\ufe0f", "a\ufe0f", "👁\ufe0f\u200d🗨\ufe0f", "x".repeat(31), "😀".repeat(31), "x".repeat(29) + " y", "ا".repeat(29) + "\u200cب", "\ufeffBo\u2066\u2069", "Bo\u{e0041}\u{e007f}", "Bo\uffff\u{1ffff}", "<b>Bo</b> & \"co\"",
  ].map((input) => ({ in: input, out: cleanName(input) })),
  texts: ["Never\u0000 Gonna", "a  b", "é".repeat(150), "雪の華\u200b (Live)", "x".repeat(201), ""].map((input) => ({ in: input, out: cleanText(input) })),
  pictures: [
    picture(1), "https://i.scdn.co/image/" + "a".repeat(32), "https://i.scdn.co/image/" + "a".repeat(31), "https://i.scdn.co/image/" + "a".repeat(65), "http://i.scdn.co/image/" + "a".repeat(40), "https://i.scdn.co/image/" + "A".repeat(40),
    "https://user@i.scdn.co/image/" + "a".repeat(40), "https://i.scdn.co@example.org/image/" + "a".repeat(40), "https://i.scdn.co:443/image/" + "a".repeat(40), "https://i.scdn.co.example.org/image/" + "a".repeat(40), "https://i.scdn.co./image/" + "a".repeat(40), "https://і.scdn.co/image/" + "a".repeat(40),
    "https://i.scdn.co/image/" + "a".repeat(40) + "?x=1", "https://i.scdn.co/image/" + "a".repeat(40) + "#x", "https://i.scdn.co/image/../" + "a".repeat(40), "https://i.scdn.co/image/" + "a".repeat(40) + "\n", " https://i.scdn.co/image/" + "a".repeat(40), "HTTPS://i.scdn.co/image/" + "a".repeat(40), "//i.scdn.co/image/" + "a".repeat(40), "data:image/png;base64,AAAA", "",
  ].map((address) => ({ address, allowed: pictureAllowed(address) })),
  state_hash: [[null, []], ["current", ["q"]], ["a", ["a", "b"]], [A, [X, A + "#2"]]].map(([current, queue]) => ({ current, queue, hash: stateHash(current, queue) })),
  song_cost: [song, added, second].map((one) => ({ song: one, cost: songCost(one) })),
};
// Invisible characters are written as \uXXXX, so that the file can be read and edited safely.
const readable = (text) => text.replace(/[^\p{L}\p{N}\p{P}\p{S}\p{Mn} \n]|[\u200b-\u206f\u2800\u3164\ufe00-\ufe0f\u0300-\u036f]/gu, (c) => [...Array(c.length)].map((_, i) => "\\u" + c.charCodeAt(i).toString(16).padStart(4, "0")).join(""));
const text = "{\n" + Object.entries(fixtures).map(([key, value]) => `${JSON.stringify(key)}: ` + (Array.isArray(value) ? `[\n${value.map((row) => " " + readable(JSON.stringify(row))).join(",\n")}\n]` : JSON.stringify(value))).join(",\n") + "\n}\n";
if (JSON.stringify(JSON.parse(text)) !== JSON.stringify(fixtures)) throw Error("the written file differs");
if (process.argv.includes("--check")) {
  if (readFileSync(file, "utf8").replaceAll("\r\n", "\n") !== text) throw Error("fixtures.json is out of date");
} else writeFileSync(file, text);
const used = new Set(messages.map((m) => m.message));
const unused = Object.keys(MESSAGES).filter((name) => /Payload$|Capabilities$/.test(name) && !used.has(name));
if (unused.length) throw Error(`without an example: ${unused}`);
console.log(`${messages.length} messages of ${new Set(messages.map((m) => m.type)).size} types equal protoc, ${text.length} characters`);
