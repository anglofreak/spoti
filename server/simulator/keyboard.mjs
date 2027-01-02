// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

// A patient host or guest at the keyboard, against which an app is tested:
//   node simulator/host.mjs
//   node simulator/guest.mjs <room code>
import { parseArgs } from "node:util";
import { createInterface } from "node:readline";
import { Guest, Host, madeUpSong } from "./person.mjs";

const stamp = () => new Date().toTimeString().slice(0, 8);
export const say = (text) => console.log(`${stamp()}  ${text}`);

export function options(more = {}) {
  return parseArgs({
    allowPositionals: true,
    options: {
      server: { type: "string", default: "ws://127.0.0.1:8080/ws" },
      name: { type: "string" },
      delay: { type: "string", default: "0" },
      drop: { type: "string", default: "0" },
      seconds: { type: "string", default: "0" },
      ...more,
    },
  });
}

/** Common to both: commands, a line about the room every ten seconds, losses on purpose, an end. */
export function atTheKeyboard(person, commands, values) {
  const all = {
    state: () => say(person.describe()),
    drop: () => (say("pulls the cable"), person.drop()),
    leave: async () => (await person.ask("leave_room", {}), quit()),
    quit: () => quit(),
    help: () => say(Object.keys(all).join(", ")),
    ...commands,
  };
  const quit = () => {
    person.stop();
    setTimeout(() => process.exit(0), 200);
  };
  person.onEnd = () => quit();
  setInterval(all.state, 10_000);
  if (+values.drop) setInterval(all.drop, values.drop * 1000);
  if (+values.seconds) setTimeout(quit, values.seconds * 1000);
  // Without a keyboard, for example in the background, the person simply stays.
  createInterface({ input: process.stdin }).on("line", async (line) => {
    const [command, ...rest] = line.trim().split(/\s+/);
    if (!command) return;
    if (!Object.hasOwn(all, command)) return say(`unknown. ${Object.keys(all).join(", ")}`);
    await all[command](...rest);
  });
  say(`commands: ${Object.keys(all).join(", ")}`);
}
let added = 1000;
export const nextSong = () => madeUpSong(++added);
export { Guest, Host, madeUpSong };
