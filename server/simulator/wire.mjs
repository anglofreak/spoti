// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

// The messages as bytes and back, for the simulator, the examples and the checks.
// The fields come from proto/listentogether.proto, so there is no second list to keep up to date.
import { readFileSync } from "node:fs";
import { gunzipSync, gzipSync } from "node:zlib";

const schema = readFileSync(new URL("../proto/listentogether.proto", import.meta.url), "utf8");
/** message name -> field number -> { name, kind, many } */
export const MESSAGES = {};
for (const [, name, body] of schema.replace(/\/\/.*/g, "").matchAll(/message (\w+) \{([^}]*)\}/g)) {
  MESSAGES[name] = {};
  for (const [, many, kind, field, tag] of body.matchAll(/(repeated )?(\w+) (\w+) = (\d+);/g))
    MESSAGES[name][tag] = { name: field, kind, many: !!many };
}
const NUMBERS = new Set(["int32", "int64", "uint32", "uint64"]);
const SPECIAL = {
  playback_action: "PlaybackActionPayload",
  sync_playback: "PlaybackActionPayload",
  client_capabilities: "ClientCapabilities",
  server_capabilities: "ServerCapabilities",
};
/** The message in the payload of a type, or undefined when its payload is always empty. */
export function payloadOf(type) {
  const name = SPECIAL[type] ?? type.split("_").map((word) => word[0].toUpperCase() + word.slice(1)).join("") + "Payload";
  return MESSAGES[name] && name;
}

function varint(out, value) {
  let n = BigInt.asUintN(64, BigInt(value));
  for (; n > 127n; n >>= 7n) out.push(Number(n & 127n) | 128);
  out.push(Number(n));
}
/** Fields with their default value are left out, and fields are written by number, as protoc does. */
export function encode(message, value) {
  const out = [];
  for (const [tag, { name, kind, many }] of Object.entries(MESSAGES[message]))
    for (const one of many ? (value[name] ?? []) : [value[name]]) {
      if (one === undefined || (!many && (one === "" || one === 0 || one === "0" || one === false || one.length === 0))) continue;
      const wire = kind === "float" ? 5 : kind === "bool" || NUMBERS.has(kind) ? 0 : 2;
      varint(out, (Number(tag) << 3) | wire);
      if (kind === "bool") varint(out, 1);
      else if (wire === 0) varint(out, one);
      else if (wire === 5) out.push(...new Uint8Array(new Float32Array([one]).buffer));
      else {
        const bytes = kind === "string" ? new TextEncoder().encode(one) : kind === "bytes" ? one : encode(kind, one);
        varint(out, bytes.length);
        for (const byte of bytes) out.push(byte);
      }
    }
  return Uint8Array.from(out);
}
/** Whole numbers outside the safe range of JavaScript come back as text. */
export function decode(message, bytes) {
  const out = {};
  let at = 0;
  const number = () => {
    let n = 0n;
    for (let shift = 0n; ; shift += 7n) {
      const byte = bytes[at++];
      if (byte === undefined || shift > 63n) throw Error("damaged number");
      n |= BigInt(byte & 127) << shift;
      if (byte < 128) return n;
    }
  };
  const take = (length) => {
    if (at + length > bytes.length) throw Error("cut off");
    return bytes.subarray(at, (at += length));
  };
  while (at < bytes.length) {
    const key = Number(number());
    const field = MESSAGES[message][key >>> 3];
    const wire = key & 7;
    if (key >>> 3 === 0) throw Error("field 0");
    const raw = wire === 0 ? number() : wire === 1 ? take(8) : wire === 2 ? take(Number(number())) : wire === 5 ? take(4) : undefined;
    if (raw === undefined) throw Error(`wire type ${wire}`);
    if (!field) continue;
    const { name, kind, many } = field;
    let value;
    if (kind === "bool") value = raw !== 0n;
    else if (NUMBERS.has(kind)) {
      const n = kind.startsWith("u") ? BigInt.asUintN(64, raw) : BigInt.asIntN(64, raw);
      value = Number.isSafeInteger(Number(n)) ? Number(n) : String(n);
    } else if (kind === "float") value = new DataView(raw.buffer, raw.byteOffset, 4).getFloat32(0, true);
    else if (kind === "string") value = new TextDecoder("utf-8", { fatal: true }).decode(raw);
    else value = kind === "bytes" ? raw : decode(kind, raw);
    if (many) (out[name] ??= []).push(value);
    else out[name] = value;
  }
  return out;
}

/** One WebSocket message. Payloads above 100 bytes are compressed when that makes them smaller. */
export function pack(type, body = {}, request_id = 0, compress = true) {
  const name = payloadOf(type);
  let payload = name ? encode(name, body) : new Uint8Array();
  let compressed = false;
  if (compress && payload.length > 100) {
    const smaller = gzipSync(payload);
    if (smaller.length < payload.length) [payload, compressed] = [smaller, true];
  }
  return encode("Envelope", { type, payload, compressed, request_id });
}
export function unpack(bytes) {
  const { type = "", payload = new Uint8Array(), compressed, request_id = 0 } = decode("Envelope", bytes);
  const plain = compressed ? new Uint8Array(gunzipSync(payload)) : payload;
  const name = payloadOf(type);
  return { type, request_id, body: name ? decode(name, plain) : {}, size: bytes.length };
}
