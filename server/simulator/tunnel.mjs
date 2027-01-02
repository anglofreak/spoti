// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

// Does the server believe the address that a neighbour names in CF-Connecting-IP?
//   node simulator/tunnel.mjs ws://127.0.0.1:7780/ws       from the computer of the server: it should
//   node simulator/tunnel.mjs wss://together.example.org/ws    from outside: it must not
// Opens 40 connections with a different made-up address each. One address may have 32.
// Cloudflare refuses a connection that names an address in this header itself, with HTTP 403.
import { Connection } from "./connection.mjs";

const url = process.argv[2];
if (!url) {
  console.error("Which server? node simulator/tunnel.mjs ws://127.0.0.1:7780/ws");
  process.exit(2);
}
const open = [];
let refused = 0;
for (let i = 0; i < 40; i++) {
  const one = new Connection({ url, address: `198.51.100.${i + 1}` });
  try {
    open.push(await one.open());
  } catch (failure) {
    if (failure.status === 403 && !open.length) {
      console.log("NOT believed: the connection is refused with HTTP 403 before it reaches a room.");
      process.exit(0);
    }
    if (failure.status !== 429) {
      console.log(`No answer that says anything: ${failure.message}`);
      process.exit(2);
    }
    refused++;
  }
}
open.forEach((one) => one.close());
console.log(
  refused
    ? `NOT believed: ${open.length} connections, then ${refused} refused. All of them count as one address.`
    : "Believed: all 40 connections, each with an address of its own.",
);
setTimeout(() => process.exit(0), 300);
