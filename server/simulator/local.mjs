// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

// Starts a server of its own for the checks and measurements, or uses one that runs already.
import { execFileSync, spawn } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import net from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { wait } from "./connection.mjs";

const freePort = () =>
  new Promise((done) => {
    const probe = net.createServer().listen(0, "127.0.0.1", () => {
      const { port } = probe.address();
      probe.close(() => done(port));
    });
  });

export class LocalServer {
  constructor(program, more = {}) {
    Object.assign(this, { program, more });
    this.folder = mkdtempSync(join(tmpdir(), "together-"));
    this.log = "";
  }
  async start() {
    this.port ??= await freePort();
    const env = { ...process.env, PORT: String(this.port), DATABASE_FILE: join(this.folder, "rooms.db"), RUST_LOG: "info", ...this.more };
    this.process = spawn(this.program, { env, stdio: ["ignore", "pipe", "inherit"] });
    this.process.stdout.on("data", (text) => (this.log += text));
    this.ended = new Promise((done) => this.process.on("exit", (code, signal) => done(code ?? signal)));
    this.url = `ws://127.0.0.1:${this.port}/ws`;
    for (let i = 0; i < 100; i++) {
      if (await this.health().catch(() => "")) return this;
      await wait(50);
    }
    throw Error("the server does not start");
  }
  async health() {
    const answer = await fetch(`http://127.0.0.1:${this.port}/health`);
    return answer.ok ? answer.text() : "";
  }
  /** At once, without a chance to save: what a crash or a loss of power leaves. */
  async kill() {
    this.process.kill("SIGKILL");
    await this.ended;
  }
  /** Memory in MB and seconds of processor time. */
  usage() {
    const { pid } = this.process;
    if (process.platform === "win32") {
      const ask = `$p = Get-Process -Id ${pid}; [string]::Join(' ', @($p.WorkingSet64, $p.PrivateMemorySize64, [long]$p.TotalProcessorTime.TotalMilliseconds))`;
      const [resident, own, cpu] = execFileSync("powershell", ["-NoProfile", "-Command", ask]).toString().trim().split(" ").map(Number);
      return { residentMB: resident / 2 ** 20, privateMB: own / 2 ** 20, cpuSeconds: cpu / 1000 };
    }
    const status = readFileSync(`/proc/${pid}/status`, "utf8");
    const kilobytes = (name) => +status.match(new RegExp(`${name}:\\s+(\\d+)`))[1];
    const times = readFileSync(`/proc/${pid}/stat`, "utf8").split(") ")[1].split(" ");
    return { residentMB: kilobytes("VmRSS") / 1024, privateMB: kilobytes("RssAnon") / 1024, cpuSeconds: (+times[11] + +times[12]) / 100 };
  }
  async stop() {
    this.process.kill("SIGKILL");
    await this.ended;
    rmSync(this.folder, { recursive: true, force: true });
  }
}
