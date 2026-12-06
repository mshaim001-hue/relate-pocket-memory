/// <reference types="node" />
import { spawn, type ChildProcess } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { createServer } from "node:net";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

/**
 * Runs the real Worker under `wrangler dev` (workerd, local KV and Durable
 * Object storage). The OAuth provider and the PhoneSession object only run
 * there, so the sign-in tests drive it over HTTP and WebSocket like an agent
 * and a phone would.
 */
export interface RunningRelay {
  base: string;
  phoneToken: string;
  clientToken: string;
  stop(): Promise<void>;
}

const root = resolve(dirname(fileURLToPath(import.meta.url)), "../..");

function freePort(): Promise<number> {
  return new Promise((resolvePort, reject) => {
    const server = createServer();
    server.once("error", reject);
    server.listen(0, "127.0.0.1", () => {
      const address = server.address();
      const port = typeof address === "object" && address != null ? address.port : 0;
      server.close(() => resolvePort(port));
    });
  });
}

export async function startRelay(vars: Record<string, string> = {}): Promise<RunningRelay> {
  const port = await freePort();
  const inspector = await freePort();
  const state = mkdtempSync(join(tmpdir(), "pocket-relay-"));
  const phoneToken = "phone-token-for-tests";
  const clientToken = "client-token-for-tests";
  const all: Record<string, string> = { PHONE_TOKEN: phoneToken, CLIENT_TOKEN: clientToken, ...vars };
  const args = [
    "dev",
    "--ip",
    "127.0.0.1",
    "--port",
    String(port),
    "--inspector-port",
    String(inspector),
    "--persist-to",
    state,
    // wrangler.toml routes the Worker to mcp.underdot.net. Without this, wrangler dev
    // rewrites each request to http://mcp.underdot.net, which OAuth refuses (http off loopback).
    "--local-upstream",
    `127.0.0.1:${port}`,
    "--var",
    ...Object.entries(all).map(([key, value]) => `${key}:${value}`),
  ];
  const child: ChildProcess = spawn(join(root, "node_modules/.bin/wrangler"), args, {
    cwd: root,
    env: { ...process.env, WRANGLER_SEND_METRICS: "false", NO_COLOR: "1", CI: "1" },
    stdio: ["ignore", "pipe", "pipe"],
  });
  let log = "";
  child.stdout?.on("data", (chunk: Buffer) => (log += chunk.toString()));
  child.stderr?.on("data", (chunk: Buffer) => (log += chunk.toString()));
  let exited = false;
  child.once("exit", () => (exited = true));

  const base = `http://127.0.0.1:${port}`;
  const deadline = Date.now() + 90_000;
  for (;;) {
    if (exited) throw new Error(`wrangler dev exited early:\n${log}`);
    if (Date.now() > deadline) {
      child.kill("SIGKILL");
      throw new Error(`wrangler dev did not start in time:\n${log}`);
    }
    try {
      const response = await fetch(`${base}/status`);
      if (response.ok) break;
    } catch {
      // not listening yet
    }
    await new Promise((r) => setTimeout(r, 300));
  }
  return {
    base,
    phoneToken,
    clientToken,
    async stop() {
      if (!exited) {
        const closed = new Promise<void>((r) => child.once("exit", () => r()));
        child.kill("SIGTERM");
        const timer = setTimeout(() => child.kill("SIGKILL"), 5000);
        await closed;
        clearTimeout(timer);
      }
      rmSync(state, { recursive: true, force: true });
    },
  };
}
