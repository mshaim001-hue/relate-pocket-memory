import { DurableObject } from "cloudflare:workers";
import {
  classifyRpc,
  decide,
  jsonRpcError,
  localResponse,
  offlineReadResult,
  queuedWriteResult,
  rpcId,
} from "./protocol";
import { encodeRpc, encodeWelcome, parsePhoneMessage } from "./phone";

const QUEUE_LIMIT = 100;
const FORWARD_TIMEOUT_MS = 20_000;

/**
 * One phone session for this relay. Holds the outbound WebSocket and the
 * propose_write queue. It does not read the R2 snapshot.
 */
export class PhoneSession extends DurableObject<Env> {
  private readonly pending = new Map<string, {
    resolve: (body: string) => void;
    reject: (err: Error) => void;
  }>();
  private readonly inflight = new Set<string>();

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    ctx.blockConcurrencyWhile(async () => {
      this.ctx.storage.sql.exec(`
        CREATE TABLE IF NOT EXISTS queued_rpc (
          id TEXT PRIMARY KEY,
          body TEXT NOT NULL,
          created_at INTEGER NOT NULL
        )
      `);
    });
  }

  async fetch(request: Request): Promise<Response> {
    if (request.headers.get("Upgrade")?.toLowerCase() === "websocket") {
      return this.acceptPhone();
    }
    const url = new URL(request.url);
    if (request.method === "POST" && url.pathname === "/mcp") {
      return this.handleMcp(await request.text());
    }
    return new Response("not found", { status: 404 });
  }

  async webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): Promise<void> {
    const text = typeof message === "string" ? message : new TextDecoder().decode(message);
    const parsed = parsePhoneMessage(text);
    if (parsed.type === "hello") {
      this.flush(ws);
      return;
    }
    if (parsed.type !== "rpc_result") return;
    this.ctx.storage.sql.exec("DELETE FROM queued_rpc WHERE id = ?", parsed.id);
    this.inflight.delete(parsed.id);
    const waiter = this.pending.get(parsed.id);
    if (waiter != null) {
      this.pending.delete(parsed.id);
      waiter.resolve(parsed.body);
    }
  }

  async webSocketClose(ws: WebSocket): Promise<void> {
    this.inflight.clear();
    for (const [id, waiter] of this.pending) {
      this.pending.delete(id);
      waiter.reject(new Error("phone offline"));
    }
    if (ws.readyState === WebSocket.OPEN) ws.close(1000, "closed");
  }

  private acceptPhone(): Response {
    const pair = new WebSocketPair();
    const client = pair[0];
    const server = pair[1];
    this.ctx.acceptWebSocket(server);
    for (const existing of this.ctx.getWebSockets()) {
      if (existing !== server) existing.close(4000, "replaced");
    }
    const queued = this.queueCount();
    server.send(encodeWelcome(queued));
    console.log(JSON.stringify({ event: "phone_connected", queued }));
    return new Response(null, { status: 101, webSocket: client });
  }

  private handleMcp(body: string): Response | Promise<Response> {
    const kind = classifyRpc(body);
    const online = this.phoneSocket() != null;
    const action = decide(online, kind);
    console.log(JSON.stringify({ event: "mcp", action, online }));
    if (action === "invalid" && kind.kind === "invalid") return jsonResponse(kind.response, 200);
    if (action === "accept-notification") return new Response(null, { status: 202 });
    if (action === "offline-read") return jsonResponse(offlineReadResult(rpcId(body)), 200);
    if (action === "queue-write") return this.enqueue(body);
    if (action === "local") {
      const local = localResponse(body);
      return jsonResponse(local ?? jsonRpcError(rpcId(body), -32601, "method not found"), 200);
    }
    return this.forward(body);
  }

  private enqueue(body: string): Response {
    if (this.queueCount() >= QUEUE_LIMIT) {
      return jsonResponse(jsonRpcError(rpcId(body), -32000, "proposal queue is full"), 200);
    }
    const queueId = crypto.randomUUID();
    this.ctx.storage.sql.exec(
      "INSERT INTO queued_rpc (id, body, created_at) VALUES (?, ?, ?)",
      queueId,
      body,
      Date.now(),
    );
    console.log(JSON.stringify({ event: "queued_write", queueId }));
    return jsonResponse(queuedWriteResult(rpcId(body), queueId), 200);
  }

  private async forward(body: string): Promise<Response> {
    const ws = this.phoneSocket();
    if (ws == null) return jsonResponse(offlineReadResult(rpcId(body)), 200);
    const id = crypto.randomUUID();
    const result = this.waitFor(id);
    ws.send(encodeRpc(id, body));
    try {
      const answered = await result;
      if (answered.length === 0) return new Response(null, { status: 202 });
      return jsonResponse(answered, 200);
    } catch (err) {
      const message = err instanceof Error ? err.message : "phone timeout";
      return jsonResponse(jsonRpcError(rpcId(body), -32000, message), 200);
    }
  }

  private waitFor(id: string): Promise<string> {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        if (!this.pending.has(id)) return;
        this.pending.delete(id);
        reject(new Error("phone timeout"));
      }, FORWARD_TIMEOUT_MS);
      this.pending.set(id, {
        resolve: (body) => {
          clearTimeout(timer);
          resolve(body);
        },
        reject: (err) => {
          clearTimeout(timer);
          reject(err);
        },
      });
    });
  }

  private flush(ws: WebSocket): void {
    const rows = this.ctx.storage.sql
      .exec("SELECT id, body FROM queued_rpc ORDER BY created_at")
      .toArray();
    for (const row of rows) {
      const id = String(row.id);
      const body = String(row.body);
      if (this.inflight.has(id)) continue;
      this.inflight.add(id);
      ws.send(encodeRpc(id, body));
    }
    console.log(JSON.stringify({ event: "flushed", count: rows.length }));
  }

  private queueCount(): number {
    const row = this.ctx.storage.sql.exec("SELECT COUNT(*) AS n FROM queued_rpc").one();
    return Number(row.n);
  }

  private phoneSocket(): WebSocket | null {
    for (const ws of this.ctx.getWebSockets()) {
      if (ws.readyState === WebSocket.OPEN) return ws;
    }
    return null;
  }
}

function jsonResponse(body: string, status: number): Response {
  return new Response(body, {
    status,
    headers: { "content-type": "application/json" },
  });
}
