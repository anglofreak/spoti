// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

// Somebody in a room: connects, keeps the clock, follows the room and comes back after a loss, as
// PROTOCOL.md describes it for the apps. Nothing is played; the position is only computed.
import { createHash, randomInt } from "node:crypto";
import { Connection, wait } from "./connection.mjs";
import { songCost, stateHash } from "./rules.mjs";

/** A song that nobody can play, with an id of the kind that songs without a Spotify id have. */
export function madeUpSong(number, minutes = 3) {
  const song = { title: `Song ${number}`, artist: "The Simulators", album: "Made Up", duration: minutes * 60_000 + number };
  return { id: songId(song), ...song, explicit: 1 };
}
export function songId(song) {
  const text = [song.title, song.artist ?? "", song.album ?? "", song.duration ?? 0].map((part) => part + "\n").join("");
  return "x:" + createHash("sha256").update(text).digest("hex").slice(0, 32);
}
/** The song with an id that is not yet used in this room (PROTOCOL.md 6.1). */
export function withFreeId(song, used) {
  const id = song.id.replace(/#\d+$/, "");
  let free = id;
  for (let copy = 2; used.has(free); copy++) free = `${id}#${copy}`;
  return { ...song, id: free };
}

export class Person {
  constructor({ url, name = "Simulator", address, from, delay, guestOnly = false, log = () => {} }) {
    Object.assign(this, { url, name, address, from, delay, guestOnly, log });
    this.stopped = false;
    this.token = "";
    this.answers = [];
    this.timers = [];
    this.forget();
  }
  forget() {
    this.token = this.userId = this.code = "";
    this.room = undefined;
    this.waitingToJoin = false;
    this.changed = 0;
  }
  get isHost() {
    return !!this.room && this.room.host_id === this.userId;
  }

  // Connection
  async connect() {
    const connection = new Connection({
      url: this.url, address: this.address, from: this.from, delay: this.delay,
      onMessage: (message) => this.receive(message),
      onClose: (code, reason) => this.lost(connection, code, reason),
    });
    await connection.open();
    this.connection = connection;
    const hello = await connection.hello({ guest_only: this.guestOnly });
    if (hello.type === "error") throw Error(hello.body.code);
    this.answers = [];
    this.sequence = 0;
    for (const at of [0, 2, 4, 6, 8]) this.timers.push(setTimeout(() => this.ping(), at * 1000));
    this.timers.push(setInterval(() => this.ping(), 30_000));
  }
  async lost(connection, code, reason) {
    if (connection !== this.connection) return;
    this.connection = undefined;
    this.timers.splice(0).forEach(clearTimeout);
    if (this.stopped) return;
    this.log(`connection lost (${code}${reason && " " + reason})`);
    if (code === 1008 || code === 4001) return this.forget();
    let pause = this.restartIn ?? 1000;
    this.restartIn = undefined;
    while (!this.stopped) {
      await wait(pause + randomInt(Math.ceil(pause / 2) + 1));
      pause = Math.min(Math.max(pause, 1000) * 2, 60_000);
      try {
        await this.connect();
        if (this.token) await this.comeBack();
        return;
      } catch (failure) {
        this.log(`not back yet: ${failure.message}`);
      }
    }
  }
  async comeBack() {
    const { type, body } = await this.connection.ask("reconnect", { session_token: this.token });
    if (type === "reconnected") {
      this.log(`back as ${body.is_host ? "host" : "guest"}`);
      this.onReturn?.();
    } else if (body.code === "session_not_found" || body.code === "session_expired") {
      this.log("the room is gone");
      this.forget();
      this.onEnd?.(body.code);
    } else throw Error(body.code);
  }
  /** Pulls the cable. The person comes back by themselves. */
  drop() {
    this.connection?.drop();
  }
  stop() {
    this.stopped = true;
    this.timers.splice(0).forEach(clearTimeout);
    this.connection?.close();
  }
  async ask(type, body) {
    if (!this.connection) return this.log("not connected"), { type: "error", body: { code: "not_connected" } };
    const answer = await this.connection.ask(type, body).catch((failure) => ({ type: "error", body: { code: failure.message } }));
    if (answer.type === "error") this.log(`${type}: ${answer.body.code}`);
    return answer;
  }

  // Clock and position
  ping() {
    if (!this.connection?.isOpen) return;
    const ping = { client_time: Math.round(performance.now()), sequence: ++this.sequence };
    const song = this.room?.current_track;
    // Right after a change the server's queue and this one differ for a moment.
    if (this.room && performance.now() - this.changed > 2000) Object.assign(ping, { has_state_hash: true, state_hash: stateHash(song?.id, (this.room.queue ?? []).map((s) => s.id)) });
    if (this.room && song && this.room.is_playing && this.answers.length)
      Object.assign(ping, { has_position: true, track_id: song.id, position: this.position(), position_captured_at_server_time: this.serverNow() });
    this.connection.send("ping", ping);
  }
  serverNow() {
    const best = this.answers.reduce((a, b) => (b && (!a || b.trip < a.trip) ? b : a), undefined);
    return Math.round(performance.now() + (best?.offset ?? 0));
  }
  position() {
    const room = this.room;
    if (!room) return 0;
    const now = (room.position ?? 0) + (room.is_playing ? this.serverNow() - (room.last_update ?? 0) : 0);
    return Math.max(0, Math.min(Math.round(now), room.current_track?.duration || Infinity));
  }

  // What arrives
  receive({ type, body, request_id }) {
    const room = this.room;
    switch (type) {
      case "pong": {
        const received = performance.now();
        const { client_time = 0, server_receive_time: there = 0, server_send_time: back = 0 } = body;
        this.answers.push({ trip: received - client_time - (back - there), offset: (there - client_time + back - received) / 2 });
        this.answers.splice(0, this.answers.length - 8);
        if (body.drift_valid) this.log(`drift ${body.drift_ms ?? 0} ms`);
        if (body.state_mismatch) this.log("the queue differed, a full state follows");
        break;
      }
      case "room_created":
        this.token = body.session_token;
        this.userId = body.user_id;
        this.code = body.room_code;
        this.room = { host_id: body.user_id, users: [{ user_id: body.user_id, username: this.name, is_connected: true }] };
        break;
      case "join_approved":
      case "reconnected":
        this.token ||= body.session_token;
        this.userId = body.user_id;
        this.code = body.room_code;
        this.room = body.state;
        this.waitingToJoin = false;
        this.changed = 0;
        break;
      case "sync_state":
        if (room) Object.assign(room, { current_track: undefined, is_playing: false, position: 0, queue: [], queue_title: "" }, body);
        break;
      case "sync_playback":
        if (room) this.follow(room, body);
        break;
      case "host_changed":
        if (!room) break;
        room.owner_id = body.temporary ? room.owner_id || room.host_id : "";
        room.host_id = body.new_host_id;
        this.log(`${body.new_host_name} leads${body.temporary ? " for now" : ""}`);
        break;
      case "user_joined":
      case "user_reconnected":
      case "user_disconnected":
      case "user_left":
        if (room) {
          room.users = (room.users ?? []).filter((user) => user.user_id !== body.user_id);
          if (type !== "user_left") room.users.push({ ...body, is_connected: type !== "user_disconnected" });
        }
        this.log(`${body.username} ${{ user_joined: "is here", user_reconnected: "is back", user_disconnected: "is away", user_left: "has left" }[type]}`);
        break;
      case "room_settings":
        if (room) room.settings = body.settings ?? {};
        this.log(`settings: ${JSON.stringify(body.settings ?? {})}`);
        break;
      case "server_restarting":
        this.restartIn = (body.eta_ms ?? 0) + randomInt(3000);
        break;
      case "kicked":
      case "join_rejected":
        this.log(`${type}: ${body.code}`);
        this.forget();
        this.onEnd?.(body.code);
        break;
      case "error":
        if (!request_id) this.log(`the server says ${body.code}`);
    }
    this.onMessage?.({ type, body, request_id });
  }
  follow(room, p) {
    this.changed = performance.now();
    if ((p.revision ?? 0) < (room.revision ?? 0)) return;
    room.revision = p.revision;
    if (["change_track", "sync_queue", "queue_add", "queue_remove", "queue_clear"].includes(p.action)) {
      room.queue = p.queue ?? [];
      room.queue_title = p.queue_title ?? room.queue_title;
    }
    if (p.action === "change_track" || p.action === "update_track") room.current_track = p.track_info;
    const playing = { change_track: false, play: true, pause: false }[p.action] ?? room.is_playing;
    if (["change_track", "play", "pause", "seek"].includes(p.action))
      Object.assign(room, { is_playing: playing, position: p.position ?? 0, last_update: p.server_time });
  }
  describe() {
    const room = this.room;
    if (!room) return this.waitingToJoin ? "waiting to be let in" : "in no room";
    const at = this.position() / 1000;
    const time = `${Math.floor(at / 60)}:${String(Math.floor(at % 60)).padStart(2, "0")}`;
    const song = room.current_track;
    const people = (room.users ?? []).map((u) => u.username + (u.user_id === room.host_id ? " (host)" : "") + (u.is_connected ? "" : " (away)"));
    return `room ${this.code} | ${song ? `${room.is_playing ? "playing" : "paused"} ${song.title} - ${song.artist} ${time}` : "no song"} | ${room.queue?.length ?? 0} next | ${people.join(", ")}`;
  }
}

export class Guest extends Person {
  async join(code) {
    const answer = await this.ask("join_room", { room_code: code, username: this.name });
    this.waitingToJoin = answer.type === "ack" && !this.room;
    return answer;
  }
  follow(room, p) {
    super.follow(room, p);
    if (p.action === "change_track" && p.track_info) this.connection.send("buffer_ready", { track_id: p.track_info.id, track_revision: p.revision });
  }
  suggest(song) {
    return this.ask("suggest_track", { track_info: song });
  }
  press(action, more = {}) {
    return this.ask("guest_action", { action, track_id: this.room?.current_track?.id, ...more });
  }
}

/** Leads a room from a list of songs: reports, answers questions and carries out what guests press. */
export class Host extends Person {
  songs = [];
  playing = false;
  at = 0;
  since = 0;
  before = [];
  admit = true;
  seen = new Set();
  constructor(options) {
    super(options);
    this.settings = { guests_control: !!options.guestsControl, open_door: !!options.openDoor };
  }
  async start(songs) {
    this.songs = songs;
    const answer = await this.ask("create_room", { username: this.name });
    if (answer.type !== "room_created") throw Error(answer.body.code);
    await this.set(this.settings);
    this.reports = 0;
    await this.play(true);
    this.clock = setInterval(() => this.tick(), 250);
    return this.code;
  }
  get current() {
    return this.songs[0];
  }
  now() {
    return Math.round(this.at + (this.playing ? performance.now() - this.since : 0));
  }
  tick() {
    if (this.playing && this.current && this.now() >= this.current.duration) this.next();
    if (this.isHost && performance.now() - (this.reported ?? 0) > 30_000) this.report(this.playing ? "play" : "pause");
  }
  action(action, more = {}) {
    if (!this.isHost) return;
    this.reported = performance.now();
    return this.ask("playback_action", { action, host_sequence: (this.reports = (this.reports ?? 0) + 1), ...more });
  }
  report(action) {
    if (this.current) return this.action(action, { track_id: this.current.id, position: this.now(), captured_at_server_time: this.answers.length ? this.serverNow() : 0 });
  }
  upcoming() {
    const queue = [];
    let size = 0;
    for (const song of this.songs.slice(1, 201)) {
      size += songCost(song);
      if (size > 100 * 1024) break;
      queue.push(song);
    }
    return queue;
  }
  /** Two messages, as for every new song: what it is, and that it plays. */
  async play(playing = this.playing) {
    this.playing = playing;
    this.at = 0;
    this.since = performance.now();
    if (!this.current) return this.log("no more songs");
    this.log(`plays ${this.current.title}`);
    const change = this.action("change_track", { track_info: this.current, queue: this.upcoming(), queue_title: "Simulator", replace_queue: true });
    const play = this.playing && this.report("play");
    await Promise.all([change, play]);
  }
  set(settings) {
    this.settings = { ...this.settings, ...settings };
    return this.ask("room_settings", { settings: this.settings });
  }
  toggle(playing) {
    this.at = this.now();
    this.since = performance.now();
    this.playing = playing;
    return this.report(playing ? "play" : "pause");
  }
  seek(position) {
    this.at = Math.max(0, position);
    this.since = performance.now();
    return this.report("seek");
  }
  next() {
    if (this.songs.length < 2) return this.log("no more songs"), this.toggle(false);
    this.before.push(this.songs.shift());
    return this.play(true);
  }
  previous() {
    if (!this.before.length) return this.seek(0);
    this.songs.unshift(this.before.pop());
    return this.play(true);
  }
  sendQueue() {
    return this.action("sync_queue", { queue: this.upcoming(), queue_title: "Simulator" });
  }
  /** Behind the songs that others have added before, in front of the host's own. */
  async add(song) {
    const added = withFreeId(song, new Set(this.songs.map((one) => one.id)));
    let at = 1;
    while (this.songs[at]?.added_by) at++;
    this.songs.splice(at, 0, added);
    await this.sendQueue();
  }
  receive(message) {
    super.receive(message);
    const { type, body } = message;
    if (type === "join_request" && !this.seen.has(body.user_id)) {
      this.seen.add(body.user_id);
      this.log(`${body.username} wants to join${body.removed_before ? " (was removed before)" : ""}`);
      if (this.admit) this.ask("approve_join", { user_id: body.user_id });
    }
    if (type === "suggestion_received" && !this.seen.has(body.suggestion_id)) {
      this.seen.add(body.suggestion_id);
      this.log(`${body.from_username} adds ${body.track_info.title}`);
      this.add(body.track_info).then(() => this.ask("approve_suggestion", { suggestion_id: body.suggestion_id, placed: true }));
    }
    if (type === "guest_action") this.carryOut(body);
    if (type === "host_changed" && this.isHost) this.reports = 0;
  }
  carryOut({ action, track_id = "", before_id = "", position = 0, username }) {
    this.log(`${username} presses ${action}`);
    if (["play", "pause", "seek", "next", "previous"].includes(action) && track_id && track_id !== this.current?.id) return;
    if (action === "play" || action === "pause") return this.toggle(action === "play");
    if (action === "seek") return this.seek(position);
    if (action === "next") return this.next();
    if (action === "previous") return this.previous();
    const at = this.songs.findIndex((song, index) => index > 0 && song.id === track_id);
    if (at < 0) return;
    const [song] = this.songs.splice(at, 1);
    if (action === "move") {
      const before = before_id ? this.songs.findIndex((one, index) => index > 0 && one.id === before_id) : -1;
      this.songs.splice(before < 0 ? this.songs.length : before, 0, song);
    }
    return this.sendQueue();
  }
  /** After a loss the room gets what plays now, which may be another song than before. */
  onReturn() {
    this.reports = 0;
    if (!this.isHost) return;
    if (this.room.current_track?.id !== this.current?.id) this.action("change_track", { track_info: this.current, queue: this.upcoming(), queue_title: "Simulator", replace_queue: true });
    this.report(this.playing ? "play" : "pause");
  }
  end() {
    clearInterval(this.clock);
    return this.ask("leave_room", { end_for_all: true });
  }
  stop() {
    clearInterval(this.clock);
    super.stop();
  }
}
