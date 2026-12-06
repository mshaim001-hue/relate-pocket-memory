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
import { AGENT_HEADER, MAX_AGENT_ID_LENGTH } from "./agents";
import {
  type AuthStatus,
  AUTH_REQUEST_KEEP_MS,
  MAX_PENDING_AUTH_REQUESTS,
  authRequestTtlMs,
  effectiveStatus,
  isAuthStatus,
  isRequestId,
  newRequestId,
} from "./authRequests";
import {
  encodeAuthCancel,
  encodeAuthRequest,
  encodeRpc,
  encodeWelcome,
  parsePhoneMessage,
} from "./phone";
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
      this.ctx.storage.sql.exec(`
        CREATE TABLE IF NOT EXISTS auth_request (
          id TEXT PRIMARY KEY,
          client_name TEXT NOT NULL,
          client_domain TEXT,
          redirect_host TEXT NOT NULL,
          redirect_loopback INTEGER NOT NULL,
          oauth_request TEXT NOT NULL,
          status TEXT NOT NULL,
          created_at INTEGER NOT NULL,
          expires_at INTEGER NOT NULL
        )
      `);
      this.ctx.storage.sql.exec(`
        CREATE TABLE IF NOT EXISTS agent_usage (
          client_id TEXT PRIMARY KEY,
          last_used_at INTEGER NOT NULL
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
      return this.handleMcp(await request.text(), request.headers.get(AGENT_HEADER));
    }
    if (request.method === "POST" && url.pathname === "/auth/create") {
      return this.createAuthRequest(request);
    }
    if (request.method === "POST" && url.pathname === "/auth/poll") {
      return this.pollAuthRequest(request);
    }
    if (request.method === "GET" && url.pathname === "/agent-usage") {
      return this.agentUsage();
    }
    if (request.method === "POST" && url.pathname === "/agent-usage/forget") {
      return this.forgetAgent(request);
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
    if (parsed.type === "auth_decision") {
      this.decideAuth(ws, parsed.id, parsed.allow);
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

  private handleMcp(body: string, agentClientId: string | null): Response | Promise<Response> {
    if (agentClientId != null && agentClientId.length > 0 && agentClientId.length <= MAX_AGENT_ID_LENGTH) {
      this.ctx.storage.sql.exec(
        `INSERT INTO agent_usage (client_id, last_used_at) VALUES (?, ?)
         ON CONFLICT(client_id) DO UPDATE SET last_used_at = excluded.last_used_at`,
        agentClientId,
        Date.now(),
      );
    }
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
    this.sendPendingAuth(ws);
  }

  /**
   * Stores a sign-in request and shows it on the phone if the phone is online.
   * A phone that is offline gets it from `flush` when it reconnects, as long
   * as the request has not expired.
   */
  private async createAuthRequest(request: Request): Promise<Response> {
    const input = asRecord(await request.json().catch(() => null));
    const client = asRecord(input?.client);
    const oauthRequest = asRecord(input?.authRequest);
    if (
      client == null ||
      oauthRequest == null ||
      typeof client.clientName !== "string" ||
      typeof client.redirectHost !== "string" ||
      typeof client.redirectIsLoopback !== "boolean"
    ) {
      return new Response("bad request", { status: 400 });
    }
    const now = Date.now();
    this.expireAuthRows(now);
    this.pruneAuthRows(now);
    if (this.pendingAuthCount() >= MAX_PENDING_AUTH_REQUESTS) {
      return Response.json({ error: "too_many_pending" }, { status: 429 });
    }
    const id = newRequestId();
    const ttl = authRequestTtlMs(this.env.AUTH_REQUEST_TTL_SECONDS);
    const clientDomain = typeof client.clientDomain === "string" ? client.clientDomain : null;
    this.ctx.storage.sql.exec(
      `INSERT INTO auth_request
         (id, client_name, client_domain, redirect_host, redirect_loopback, oauth_request, status, created_at, expires_at)
       VALUES (?, ?, ?, ?, ?, ?, 'pending', ?, ?)`,
      id,
      client.clientName.slice(0, 200),
      clientDomain,
      client.redirectHost.slice(0, 300),
      client.redirectIsLoopback ? 1 : 0,
      JSON.stringify(oauthRequest),
      now,
      now + ttl,
    );
    await this.armAuthAlarm();
    const phone = this.phoneSocket();
    phone?.send(
      encodeAuthRequest({
        id,
        clientName: client.clientName.slice(0, 200),
        clientDomain,
        redirectHost: client.redirectHost.slice(0, 300),
        redirectIsLoopback: client.redirectIsLoopback,
        expiresInMs: ttl,
      }),
    );
    console.log(JSON.stringify({ event: "auth_requested", phoneOnline: phone != null }));
    return Response.json({ id, expiresInMs: ttl });
  }

  /**
   * One poll from the browser's wait page. An approved request is handed out
   * once, then it becomes `consumed`, so an authorization code is issued once.
   */
  private async pollAuthRequest(request: Request): Promise<Response> {
    const input = asRecord(await request.json().catch(() => null));
    const id = input?.id;
    if (!isRequestId(id)) return Response.json({ status: "unknown" });
    const now = Date.now();
    this.expireAuthRows(now);
    const row = this.authRow(id);
    if (row == null) return Response.json({ status: "unknown" });
    const status = effectiveStatus({ status: row.status, expiresAt: row.expiresAt }, now);
    if (status === "approved") {
      this.ctx.storage.sql.exec("UPDATE auth_request SET status = 'consumed' WHERE id = ?", id);
    }
    const handsOver = status === "approved" || status === "denied" || status === "expired";
    return Response.json({
      status,
      authRequest: handsOver ? JSON.parse(row.oauthRequest) : undefined,
    });
  }

  /** The phone answered. A late or repeated answer only makes the phone drop its card. */
  private decideAuth(ws: WebSocket, id: string, allow: boolean): void {
    const now = Date.now();
    const row = isRequestId(id) ? this.authRow(id) : null;
    if (row == null || row.status !== "pending" || row.expiresAt <= now) {
      ws.send(encodeAuthCancel(id));
      return;
    }
    this.ctx.storage.sql.exec(
      "UPDATE auth_request SET status = ? WHERE id = ? AND status = 'pending'",
      allow ? "approved" : "denied",
      id,
    );
    console.log(JSON.stringify({ event: "auth_decided", allow }));
  }

  async alarm(): Promise<void> {
    const now = Date.now();
    this.expireAuthRows(now);
    this.pruneAuthRows(now);
    await this.armAuthAlarm();
  }

  private authRow(id: string): AuthRowRecord | null {
    const rows = this.ctx.storage.sql
      .exec(
        `SELECT id, client_name, client_domain, redirect_host, redirect_loopback,
                oauth_request, status, expires_at
         FROM auth_request WHERE id = ?`,
        id,
      )
      .toArray();
    const row = rows[0];
    if (row == null || !isAuthStatus(row.status)) return null;
    return {
      id: String(row.id),
      clientName: String(row.client_name),
      clientDomain: row.client_domain == null ? null : String(row.client_domain),
      redirectHost: String(row.redirect_host),
      redirectIsLoopback: Number(row.redirect_loopback) === 1,
      oauthRequest: String(row.oauth_request),
      status: row.status,
      expiresAt: Number(row.expires_at),
    };
  }

  private pendingAuthCount(): number {
    const row = this.ctx.storage.sql
      .exec("SELECT COUNT(*) AS n FROM auth_request WHERE status = 'pending'")
      .one();
    return Number(row.n);
  }

  /** Marks late pending rows expired and tells the phone to drop their cards. */
  private expireAuthRows(now: number): void {
    const late = this.ctx.storage.sql
      .exec("SELECT id FROM auth_request WHERE status = 'pending' AND expires_at <= ?", now)
      .toArray();
    if (late.length === 0) return;
    const phone = this.phoneSocket();
    for (const row of late) {
      const id = String(row.id);
      this.ctx.storage.sql.exec("UPDATE auth_request SET status = 'expired' WHERE id = ?", id);
      phone?.send(encodeAuthCancel(id));
    }
    console.log(JSON.stringify({ event: "auth_expired", count: late.length }));
  }

  private pruneAuthRows(now: number): void {
    this.ctx.storage.sql.exec(
      "DELETE FROM auth_request WHERE status != 'pending' AND expires_at < ?",
      now - AUTH_REQUEST_KEEP_MS,
    );
  }

  private async armAuthAlarm(): Promise<void> {
    const row = this.ctx.storage.sql
      .exec("SELECT MIN(expires_at) AS next FROM auth_request WHERE status = 'pending'")
      .one();
    if (row.next == null) return;
    await this.ctx.storage.setAlarm(Math.max(Number(row.next), Date.now() + 1));
  }

  private sendPendingAuth(ws: WebSocket): void {
    const now = Date.now();
    const rows = this.ctx.storage.sql
      .exec("SELECT id FROM auth_request WHERE status = 'pending' AND expires_at > ? ORDER BY created_at", now)
      .toArray();
    for (const entry of rows) {
      const row = this.authRow(String(entry.id));
      if (row == null) continue;
      ws.send(
        encodeAuthRequest({
          id: row.id,
          clientName: row.clientName,
          clientDomain: row.clientDomain,
          redirectHost: row.redirectHost,
          redirectIsLoopback: row.redirectIsLoopback,
          expiresInMs: row.expiresAt - now,
        }),
      );
    }
  }

  private agentUsage(): Response {
    const rows = this.ctx.storage.sql.exec("SELECT client_id, last_used_at FROM agent_usage").toArray();
    return Response.json({
      usage: rows.map((row) => ({ clientId: String(row.client_id), lastUsedAt: Number(row.last_used_at) })),
    });
  }

  private async forgetAgent(request: Request): Promise<Response> {
    const input = asRecord(await request.json().catch(() => null));
    if (typeof input?.clientId !== "string") return new Response("bad request", { status: 400 });
    this.ctx.storage.sql.exec("DELETE FROM agent_usage WHERE client_id = ?", input.clientId);
    return Response.json({ forgotten: true });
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

interface AuthRowRecord {
  id: string;
  clientName: string;
  clientDomain: string | null;
  redirectHost: string;
  redirectIsLoopback: boolean;
  oauthRequest: string;
  status: AuthStatus;
  expiresAt: number;
}
function asRecord(value: unknown): Record<string, unknown> | null {
  if (value == null || typeof value !== "object" || Array.isArray(value)) return null;
  return value as Record<string, unknown>;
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
