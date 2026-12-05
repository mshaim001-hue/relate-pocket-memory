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
import {
  MAX_SNAPSHOT_BYTES,
  SNAPSHOT_FORMAT,
  checkSnapshotRequest,
  loadSnapshot,
  saveSnapshot,
  type ChunkStore,
} from "./snapshot";

const QUEUE_LIMIT = 100;
const FORWARD_TIMEOUT_MS = 20_000;

/**
 * One phone session for this relay. Holds the outbound WebSocket, the
 * propose_write queue, and the ciphertext snapshot. It does not decrypt it.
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
      this.ctx.storage.sql.exec(`
        CREATE TABLE IF NOT EXISTS snapshot_meta (
          id INTEGER PRIMARY KEY CHECK (id = 1),
          format TEXT NOT NULL,
          byte_length INTEGER NOT NULL,
          uploaded_at TEXT NOT NULL
        )
      `);
      this.ctx.storage.sql.exec(`
        CREATE TABLE IF NOT EXISTS snapshot_chunk (
          idx INTEGER PRIMARY KEY,
          bytes BLOB NOT NULL
        )
      `);
    });
  }

  async fetch(request: Request): Promise<Response> {
    if (request.headers.get("Upgrade")?.toLowerCase() === "websocket") {
      return this.acceptPhone();
    }
    const url = new URL(request.url);
    if (request.method === "GET" && url.pathname === "/session-status") {
      return this.sessionStatus();
    }
    if (request.method === "POST" && url.pathname === "/mcp") {
      return this.handleMcp(await request.text());
    }
    if (request.method === "PUT" && url.pathname === "/snapshot") {
      return this.putSnapshot(request);
    }
    if (request.method === "GET" && url.pathname === "/snapshot") {
      return this.getSnapshot();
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

  private putSnapshot(request: Request): Promise<Response> {
    const format = request.headers.get("X-Snapshot-Format");
    const declared = request.headers.get("content-length");
    const contentLength = declared == null ? null : Number(declared);
    const problem = checkSnapshotRequest(format, contentLength);
    if (problem != null) {
      return Promise.resolve(new Response(problem.message, { status: problem.status }));
    }
    return this.storeSnapshot(request, contentLength ?? 0, format ?? "");
  }

  private async storeSnapshot(request: Request, contentLength: number, format: string): Promise<Response> {
    const bytes = new Uint8Array(await request.arrayBuffer());
    if (bytes.byteLength > MAX_SNAPSHOT_BYTES) {
      return new Response("snapshot is larger than 20MB", { status: 413 });
    }
    if (bytes.byteLength !== contentLength) {
      return new Response("content-length mismatch", { status: 400 });
    }
    const stored = saveSnapshot(this.chunkStore(), bytes, format, new Date().toISOString());
    console.log(JSON.stringify({ event: "snapshot_stored", bytes: stored.bytes, format: stored.format }));
    return Response.json({ stored: true, bytes: stored.bytes, format: stored.format });
  }

  private getSnapshot(): Response {
    const stored = loadSnapshot(this.chunkStore());
    if (stored == null) return new Response("no snapshot", { status: 404 });
    const copy = new Uint8Array(stored.bytes);
    return new Response(copy.buffer, {
      status: 200,
      headers: {
        "content-type": "application/octet-stream",
        "x-snapshot-format": stored.format || SNAPSHOT_FORMAT,
      },
    });
  }

  private chunkStore(): ChunkStore {
    const sql = this.ctx.storage.sql;
    return {
      replace: (format, uploadedAt, chunks) => {
        this.ctx.storage.transactionSync(() => {
          sql.exec("DELETE FROM snapshot_chunk");
          for (let idx = 0; idx < chunks.length; idx++) {
            const chunk = chunks[idx] ?? new Uint8Array();
            sql.exec("INSERT INTO snapshot_chunk (idx, bytes) VALUES (?, ?)", idx, chunkBuffer(chunk));
          }
          const byteLength = chunks.reduce((sum, chunk) => sum + chunk.byteLength, 0);
          sql.exec(
            `INSERT INTO snapshot_meta (id, format, byte_length, uploaded_at)
             VALUES (1, ?, ?, ?)
             ON CONFLICT(id) DO UPDATE SET
               format = excluded.format,
               byte_length = excluded.byte_length,
               uploaded_at = excluded.uploaded_at`,
            format,
            byteLength,
            uploadedAt,
          );
        });
      },
      load: () => {
        const meta = sql.exec("SELECT format, uploaded_at FROM snapshot_meta WHERE id = 1").toArray();
        const row = meta[0];
        if (row == null) return null;
        const chunks = sql.exec("SELECT idx, bytes FROM snapshot_chunk ORDER BY idx").toArray();
        return {
          format: String(row.format),
          uploadedAt: String(row.uploaded_at),
          chunks: chunks.map((chunk) => bytesOf(chunk.bytes)),
        };
      },
    };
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

  /** Public facts only: no queue bodies, no ciphertext, no tokens. */
  private sessionStatus(): Response {
    const meta = this.ctx.storage.sql
      .exec("SELECT byte_length, uploaded_at FROM snapshot_meta WHERE id = 1")
      .toArray();
    const row = meta[0];
    const snapshot = row == null
      ? null
      : { bytes: Number(row.byte_length), uploadedAt: String(row.uploaded_at) };
    return Response.json({
      phoneConnected: this.phoneSocket() != null,
      queuedWrites: this.queueCount(),
      snapshot,
    });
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

function chunkBuffer(chunk: Uint8Array): ArrayBuffer {
  if (chunk.byteOffset === 0 && chunk.byteLength === chunk.buffer.byteLength) {
    return chunk.buffer as ArrayBuffer;
  }
  return chunk.slice().buffer;
}

function bytesOf(value: SqlStorageValue): Uint8Array {
  if (value instanceof ArrayBuffer) return new Uint8Array(value);
  throw new Error("snapshot chunk is not bytes");
}

function jsonResponse(body: string, status: number): Response {
  return new Response(body, {
    status,
    headers: { "content-type": "application/json" },
  });
}
