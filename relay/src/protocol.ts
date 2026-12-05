/**
 * JSON-RPC decisions for the relay.
 *
 * The phone is the only process that can run Cypher. The R2 object is
 * AES-GCM ciphertext and this module never receives a key, so an offline
 * read cannot be answered from the snapshot. It returns the text
 * "phone offline".
 */

export const PHONE_OFFLINE = "phone offline";

export const READ_TOOLS = ["get_schema", "read_cypher"] as const;

export type RpcKind =
  | { kind: "notification" }
  | { kind: "invalid"; response: string }
  | { kind: "protocol"; method: string }
  | { kind: "read"; tool: (typeof READ_TOOLS)[number] }
  | { kind: "write" }
  | { kind: "tool-other" };

export type Action =
  | "forward"
  | "local"
  | "offline-read"
  | "queue-write"
  | "accept-notification"
  | "invalid";

export function classifyRpc(body: string): RpcKind {
  let parsed: unknown;
  try {
    parsed = JSON.parse(body);
  } catch {
    return { kind: "invalid", response: jsonRpcError(null, -32700, "parse error") };
  }
  if (parsed == null || typeof parsed !== "object" || Array.isArray(parsed)) {
    return { kind: "invalid", response: jsonRpcError(null, -32600, "expected a JSON object") };
  }
  const message = parsed as Record<string, unknown>;
  const method = message.method;
  if (typeof method !== "string" || method.length === 0) {
    return { kind: "invalid", response: jsonRpcError(message.id ?? null, -32600, "missing method") };
  }
  const hasId = message.id !== undefined && message.id !== null;
  if (!hasId) return { kind: "notification" };
  if (method === "initialize" || method === "ping" || method === "tools/list") {
    return { kind: "protocol", method };
  }
  if (method !== "tools/call") return { kind: "protocol", method };
  const params = asObject(message.params);
  const name = params == null ? undefined : params.name;
  if (name === "get_schema" || name === "read_cypher") return { kind: "read", tool: name };
  if (name === "propose_write") return { kind: "write" };
  return { kind: "tool-other" };
}

export function decide(phoneOnline: boolean, kind: RpcKind): Action {
  if (kind.kind === "invalid") return "invalid";
  if (kind.kind === "notification") return phoneOnline ? "forward" : "accept-notification";
  if (phoneOnline) return "forward";
  if (kind.kind === "read" || kind.kind === "tool-other") return "offline-read";
  if (kind.kind === "write") return "queue-write";
  return "local";
}

export function rpcId(body: string): unknown {
  try {
    const parsed = JSON.parse(body) as { id?: unknown };
    return parsed.id === undefined ? null : parsed.id;
  } catch {
    return null;
  }
}

export function jsonRpcError(id: unknown, code: number, message: string): string {
  return JSON.stringify({
    jsonrpc: "2.0",
    id: id ?? null,
    error: { code, message },
  });
}

export function toolResult(id: unknown, text: string, isError: boolean): string {
  return JSON.stringify({
    jsonrpc: "2.0",
    id: id ?? null,
    result: {
      content: [{ type: "text", text }],
      isError,
    },
  });
}

/** Offline reads. No ciphertext argument: the snapshot is not an input. */
export function offlineReadResult(id: unknown): string {
  return toolResult(id, PHONE_OFFLINE, true);
}

export function queuedWriteResult(id: unknown, queueId: string): string {
  return toolResult(
    id,
    JSON.stringify({ queued: true, queueId, applied: false }),
    false,
  );
}

export function localResponse(body: string): string | null {
  const kind = classifyRpc(body);
  if (kind.kind === "invalid") return kind.response;
  if (kind.kind !== "protocol") return null;
  const id = rpcId(body);
  if (kind.method === "initialize") {
    return JSON.stringify({
      jsonrpc: "2.0",
      id,
      result: {
        protocolVersion: "2025-03-26",
        capabilities: { tools: {} },
        serverInfo: { name: "pocket-memory-relay", version: "0.1.0" },
      },
    });
  }
  if (kind.method === "ping") {
    return JSON.stringify({ jsonrpc: "2.0", id, result: {} });
  }
  if (kind.method === "tools/list") {
    return JSON.stringify({
      jsonrpc: "2.0",
      id,
      result: {
        tools: [
          {
            name: "get_schema",
            description: "List node labels and relationship types. Requires the phone.",
            inputSchema: { type: "object", properties: {} },
          },
          {
            name: "read_cypher",
            description: "Run a read-only Cypher statement on the phone.",
            inputSchema: {
              type: "object",
              properties: { query: { type: "string" } },
              required: ["query"],
            },
          },
          {
            name: "propose_write",
            description: "Queue a write for the owner to approve on the phone. The statement is not executed here.",
            inputSchema: {
              type: "object",
              properties: {
                statement: { type: "string" },
                reason: { type: "string" },
                agent: { type: "string" },
              },
              required: ["statement"],
            },
          },
        ],
      },
    });
  }
  return jsonRpcError(id, -32601, `method not found: ${kind.method}`);
}

function asObject(value: unknown): Record<string, unknown> | null {
  if (value == null || typeof value !== "object" || Array.isArray(value)) return null;
  return value as Record<string, unknown>;
}
