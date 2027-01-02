// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

// One WebSocket connection to the server. Written on plain sockets, because the checks need things
// that a finished WebSocket client does not offer: headers of their own, broken frames, a reader
// that stops, a cable that is pulled.
import { randomBytes } from "node:crypto";
import net from "node:net";
import tls from "node:tls";
import { pack, unpack } from "./wire.mjs";

export const FEATURES = [
  "request_id", "origin_tag", "drift_report", "desync_canary", "server_restarting", "suggestion_ack", "replace_queue",
  "host_sequence", "track_revision", "update_track", "guest_actions", "room_settings", "end_room", "sound", "room_preview",
];
export const wait = (ms) => new Promise((done) => setTimeout(done, ms));
let lastRequest = 0;

export class Connection {
  /**
   * address: what the tunnel would name as the address of the client. The server believes it only
   * from a trusted neighbour. from: the local address of the socket, only for 127.x.x.x.
   * delay: milliseconds that every message needs in each direction.
   */
  constructor({ url = "ws://127.0.0.1:8080/ws", address, from, origin, delay = 0, onMessage, onClose } = {}) {
    Object.assign(this, { url: new URL(url), address, from, origin, delay, onMessage, onClose });
    this.waiting = [];
    this.received = 0;
    this.sent = 0;
  }
  get isOpen() {
    return !!this.up && !this.socket.destroyed;
  }
  /** Connects and upgrades. Fails with the HTTP status when the server refuses. */
  open() {
    return new Promise((done, fail) => {
      const secure = this.url.protocol === "wss:";
      const target = { host: this.url.hostname, port: +this.url.port || (secure ? 443 : 80), localAddress: this.from };
      const socket = (this.socket = secure ? tls.connect({ ...target, servername: this.url.hostname }) : net.connect(target));
      socket.setNoDelay(true);
      let buffer = Buffer.alloc(0);
      const lines = [
        `GET ${this.url.pathname} HTTP/1.1`, `Host: ${this.url.host}`, "Connection: Upgrade", "Upgrade: websocket",
        "Sec-WebSocket-Version: 13", `Sec-WebSocket-Key: ${randomBytes(16).toString("base64")}`, "User-Agent: simulator",
      ];
      if (this.address) lines.push(`CF-Connecting-IP: ${this.address}`);
      if (this.origin) lines.push(`Origin: ${this.origin}`);
      socket.on(secure ? "secureConnect" : "connect", () => socket.write(lines.join("\r\n") + "\r\n\r\n"));
      socket.on("error", (failure) => fail(failure));
      socket.on("close", () => {
        fail(Error("connection closed"));
        this.up = false;
        for (const one of this.waiting.splice(0)) one.fail(Error("connection closed"));
        this.onClose?.(this.closeCode ?? 1006, this.closeReason ?? "");
      });
      socket.on("data", (data) => {
        this.received += data.length;
        buffer = buffer.length ? Buffer.concat([buffer, data]) : data;
        if (!this.up) {
          const end = buffer.indexOf("\r\n\r\n");
          if (end < 0) return;
          const status = +buffer.toString("latin1", 9, 12);
          if (status !== 101) {
            fail(Object.assign(Error(`HTTP ${status}`), { status }));
            return socket.destroy();
          }
          this.up = true;
          buffer = buffer.subarray(end + 4);
          done(this);
        }
        for (let frame; (frame = nextFrame(buffer)); ) {
          buffer = frame.rest;
          this.#take(frame);
        }
      });
    });
  }
  #take({ kind, body }) {
    if (kind === 9) this.frame(10, body);
    if (kind === 8) {
      this.closeCode = body.length >= 2 ? body.readUInt16BE(0) : 1005;
      this.closeReason = body.toString("utf8", 2);
      this.frame(8, body);
      this.socket.end();
    }
    if (kind === 2) {
      const message = unpack(new Uint8Array(body));
      if (this.delay) setTimeout(() => this.#give(message), this.delay);
      else this.#give(message);
    }
  }
  #give(message) {
    this.onMessage?.(message);
    const at = this.waiting.findIndex((one) => one.wanted(message));
    if (at >= 0) this.waiting.splice(at, 1)[0].done(message);
  }
  /** One frame as it is, masked with zeros. Lets the checks send every kind of nonsense. */
  frame(kind, body = Buffer.alloc(0), last = true) {
    const head = Buffer.alloc(body.length < 126 ? 6 : body.length < 65536 ? 8 : 14);
    head[0] = (last ? 128 : 0) | kind;
    if (body.length < 126) head[1] = 128 | body.length;
    else if (body.length < 65536) (head[1] = 254), head.writeUInt16BE(body.length, 2);
    else (head[1] = 255), head.writeBigUInt64BE(BigInt(body.length), 2);
    this.sent += head.length + body.length;
    if (!this.socket.destroyed) this.socket.write(Buffer.concat([head, body]));
  }
  send(type, body, id = ++lastRequest) {
    const bytes = Buffer.from(pack(type, body, id));
    if (this.delay) setTimeout(() => this.frame(2, bytes), this.delay);
    else this.frame(2, bytes);
    return id;
  }
  /** The next message for which `wanted` is a type or answers true. */
  until(wanted, ms = 10_000) {
    const test = typeof wanted === "string" ? (message) => message.type === wanted : wanted;
    return new Promise((done, fail) => {
      const one = { wanted: test, done: (m) => (clearTimeout(timer), done(m)), fail: (e) => (clearTimeout(timer), fail(e)) };
      const timer = setTimeout(() => {
        this.waiting.splice(this.waiting.indexOf(one), 1);
        fail(Error(`no answer: ${wanted}`));
      }, ms);
      this.waiting.push(one);
    });
  }
  /** Sends and gives the first message with the same request_id, which can be an error. */
  ask(type, body, ms) {
    const id = ++lastRequest;
    const answer = this.until((message) => message.request_id === id, ms);
    this.send(type, body, id);
    return answer;
  }
  hello(more = {}) {
    return this.ask("client_capabilities", {
      supports_protobuf: true, supports_compression: true, client_version: "simulator", protocol: 1, features: FEATURES, ...more,
    });
  }
  close(code = 1000) {
    const body = Buffer.alloc(2);
    body.writeUInt16BE(code);
    this.frame(8, body);
  }
  /** Like a pulled cable, as far as this program is concerned. */
  drop() {
    this.socket.destroy();
  }
}

function nextFrame(buffer) {
  if (buffer.length < 2) return;
  let size = buffer[1] & 127;
  let at = 2;
  if (size === 126) (at = 4), (size = buffer.length < 4 ? Infinity : buffer.readUInt16BE(2));
  else if (size === 127) (at = 10), (size = buffer.length < 10 ? Infinity : Number(buffer.readBigUInt64BE(2)));
  if (buffer.length < at + size) return;
  return { kind: buffer[0] & 15, body: buffer.subarray(at, at + size), rest: buffer.subarray(at + size) };
}
