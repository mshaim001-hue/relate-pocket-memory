import { tokensEqual } from "./auth";
import { classifyRpc, jsonRpcError, localResponse, rpcId } from "./protocol";

/**
 * Read link: `POST /r/<READ_LINK_TOKEN>/mcp`.
 *
 * Whoever has the link reads the whole graph, with no sign-in. It is meant to
 * be posted (for example in a Telegram channel) as an MCP server address.
 * It can only read: the tool list has get_schema and read_cypher, and
 * propose_write is refused here. read_cypher itself runs only statements the
 * phone classifies as READ. Changing the secret turns old links off.
 */

const READ_LINK = /^\/r\/([^/]+)\/mcp\/?$/;

export function readLinkToken(pathname: string): string | null {
  return READ_LINK.exec(pathname)?.[1] ?? null;
}

export type ReadLinkDecision =
  | { kind: "answer"; body: string }
  | { kind: "accepted" }
  | { kind: "forward" };

/** What to do with one JSON-RPC body that arrived on a read link. */
export function decideReadLink(body: string): ReadLinkDecision {
  const kind = classifyRpc(body);
  if (kind.kind === "invalid") return { kind: "answer", body: kind.response };
  if (kind.kind === "notification") return { kind: "accepted" };
  if (kind.kind === "protocol") {
    if (kind.method === "initialize") return { kind: "answer", body: initializeResult(rpcId(body)) };
    if (kind.method === "tools/list") return { kind: "answer", body: readToolsList(rpcId(body)) };
    return { kind: "answer", body: localResponse(body) ?? jsonRpcError(rpcId(body), -32601, "method not found") };
  }
  if (kind.kind === "read") return { kind: "forward" };
  return {
    kind: "answer",
    body: jsonRpcError(rpcId(body), -32601, "This link is read-only. Writes need the owner's own connection."),
  };
}

function initializeResult(id: unknown): string {
  return JSON.stringify({
    jsonrpc: "2.0",
    id,
    result: {
      protocolVersion: "2025-03-26",
      capabilities: { tools: {} },
      serverInfo: { name: "pocket-memory-read", version: "0.1.0" },
      instructions:
        "Read-only access to a Pocket Memory knowledge graph kept on the owner's phone. " +
        "Call get_schema first to see the labels and relationship types, then read_cypher with a MATCH query.",
    },
  });
}

function readToolsList(id: unknown): string {
  return JSON.stringify({
    jsonrpc: "2.0",
    id,
    result: {
      tools: [
        {
          name: "get_schema",
          description: "List node labels and relationship types in the graph.",
          inputSchema: { type: "object", properties: {} },
          annotations: { readOnlyHint: true },
        },
        {
          name: "read_cypher",
          description:
            "Run a read-only Cypher query, for example MATCH (h:Hackathon) RETURN h.name, h.status. Writes are refused.",
          inputSchema: {
            type: "object",
            properties: { query: { type: "string" } },
            required: ["query"],
          },
          annotations: { readOnlyHint: true },
        },
      ],
    },
  });
}

/** True only when the secret is set and the link carries it. */
export async function readLinkAllowed(token: string, secret: string | undefined): Promise<boolean> {
  if (secret == null || secret.length < 16) return false;
  return tokensEqual(token, secret);
}
