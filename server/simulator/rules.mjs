// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

// The rules that the server and both apps share: clean texts, allowed pictures, the check number of
// the queue and its size. PROTOCOL.md describes them; src/validation.rs is the server's copy.
import { crc32 } from "node:zlib";

const within = (ranges) => (c) => ranges.some(([from, to = from]) => c >= from && c <= to);
const isSpace = within([[0x09, 0x0d], [0x20], [0x85], [0xa0], [0x1680], [0x2000, 0x200a], [0x2028, 0x2029], [0x202f], [0x205f], [0x3000]]);
// Control characters, direction marks and characters without a shape of their own.
const isHidden = within([
  [0x00, 0x1f], [0x7f, 0x9f], [0xad], [0x34f], [0x61c], [0x115f, 0x1160], [0x17b4, 0x17b5], [0x180b, 0x180f],
  [0x200b], [0x200e, 0x200f], [0x202a, 0x202e], [0x2060, 0x206f], [0x2800], [0x3164], [0xfdd0, 0xfdef], [0xfe00, 0xfe0e],
  [0xfeff], [0xffa0], [0xfff0, 0xfffc], [0x1bca0, 0x1bca3], [0x1d173, 0x1d17a], [0xe0000, 0xe0fff],
]);
// Marks that are drawn above or below the letter before them.
const isMark = within([
  [0x300, 0x36f], [0x483, 0x489], [0x591, 0x5bd], [0x5bf], [0x5c1, 0x5c2], [0x5c4, 0x5c5], [0x5c7], [0x610, 0x61a], [0x64b, 0x65f],
  [0x670], [0x6d6, 0x6dc], [0x6df, 0x6e4], [0x6e7, 0x6e8], [0x6ea, 0x6ed], [0xe31], [0xe34, 0xe3a], [0xe47, 0xe4e], [0xeb1],
  [0xeb4, 0xebc], [0xec8, 0xece], [0x1ab0, 0x1aff], [0x1dc0, 0x1dff], [0x20d0, 0x20ff], [0x302a, 0x302f], [0x3099, 0x309a], [0xfe20, 0xfe2f],
]);
const isJoiner = (c) => c === 0x200c || c === 0x200d;
// In the older spelling of Malayalam this pair makes one letter that often ends a name.
const isFinalLetter = (before, c) => before === 0xd4d && c === 0x200d;

export function clean(text, maxBytes, maxCharacters = Infinity) {
  const out = [];
  let joiner = 0;
  let marks = 0;
  for (const character of text) {
    let c = character.codePointAt(0);
    if (isSpace(c)) c = 0x20;
    const last = out.at(-1) ?? 0x20;
    if (c === 0x20) {
      joiner = 0;
      marks = 0;
      if (last !== 0x20) out.push(c);
    } else if (!joiner && isFinalLetter(last, c)) {
      out.push(c);
    } else if (isJoiner(c)) {
      if (last >= 0x600 && !isJoiner(last) && !joiner) joiner = c;
    } else if (c === 0xfe0f) {
      if (last >= 0x2000 && !isJoiner(last) && last !== 0xfe0f && !joiner) out.push(c);
    } else if (!isHidden(c) && (c & 0xfffe) !== 0xfffe && (c < 0xd800 || c > 0xdfff)) {
      marks = isMark(c) ? marks + 1 : 0;
      if (marks > 3) continue;
      if (joiner && c >= 0x600) out.push(joiner);
      joiner = 0;
      out.push(c);
    }
  }
  let bytes = 0;
  let end = 0;
  while (end < out.length && end < maxCharacters) {
    bytes += out[end] < 0x80 ? 1 : out[end] < 0x800 ? 2 : out[end] < 0x10000 ? 3 : 4;
    if (bytes > maxBytes) break;
    end++;
  }
  while (end > 0 && (out[end - 1] === 0x20 || (isJoiner(out[end - 1]) && !isFinalLetter(out[end - 2], out[end - 1])))) end--;
  return out.slice(0, end).map((c) => String.fromCodePoint(c)).join("");
}
export const cleanName = (name) => clean(name, 120, 30);
export const cleanText = (text) => clean(text, 200);
export const pictureAllowed = (address) => /^https:\/\/i\.scdn\.co\/image\/[0-9a-f]{32,64}$/.test(address) && !address.endsWith("\n");

/** CRC-32 of the ids of the current song and the queue, each followed by a line feed. */
export const stateHash = (current, queue) => crc32([current ?? "", ...queue].map((id) => id + "\n").join(""));

/** What a song counts towards the 100 KiB of a queue: 32 and the UTF-8 bytes of its texts. */
export const songCost = (song) =>
  ["id", "title", "artist", "album", "thumbnail", "suggested_by", "isrc", "added_by"].reduce((sum, key) => sum + Buffer.byteLength(song[key] ?? ""), 32);
