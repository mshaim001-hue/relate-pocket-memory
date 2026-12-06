import { describe, expect, it } from "vitest";
import { summarizeAgents } from "../src/agents";
import {
  AUTH_REQUEST_TTL_MS,
  authRequestTtlMs,
  effectiveStatus,
  isRequestId,
  newRequestId,
} from "../src/authRequests";
import { encodeAuthRequest, parsePhoneMessage } from "../src/phone";
import { decideReadLink, readLinkAllowed, readLinkToken } from "../src/readLink";

describe("sign-in request lifetime", () => {
  it("expires after five minutes by default", () => {
    expect(AUTH_REQUEST_TTL_MS).toBe(300_000);
    expect(authRequestTtlMs(undefined)).toBe(300_000);
    expect(authRequestTtlMs("nonsense")).toBe(300_000);
    expect(authRequestTtlMs("0")).toBe(300_000);
    expect(authRequestTtlMs("4")).toBe(4000);
  });

  it("treats a late pending request as expired and leaves answered ones alone", () => {
    expect(effectiveStatus({ status: "pending", expiresAt: 1000 }, 999)).toBe("pending");
    expect(effectiveStatus({ status: "pending", expiresAt: 1000 }, 1000)).toBe("expired");
    expect(effectiveStatus({ status: "approved", expiresAt: 1000 }, 5000)).toBe("approved");
  });

  it("makes unguessable ids and rejects anything else", () => {
    const id = newRequestId();
    expect(isRequestId(id)).toBe(true);
    expect(id).not.toBe(newRequestId());
    expect(isRequestId("abc")).toBe(false);
    expect(isRequestId(42)).toBe(false);
  });
});

describe("auth frames", () => {
  it("reads allow and deny, and nothing else", () => {
    expect(parsePhoneMessage('{"type":"auth_decision","id":"a","decision":"allow"}')).toEqual({
      type: "auth_decision",
      id: "a",
      allow: true,
    });
    expect(parsePhoneMessage('{"type":"auth_decision","id":"a","decision":"deny"}')).toMatchObject({ allow: false });
    expect(parsePhoneMessage('{"type":"auth_decision","id":"a","decision":"yes"}')).toEqual({ type: "unknown" });
    expect(parsePhoneMessage('{"type":"auth_decision","decision":"allow"}')).toEqual({ type: "unknown" });
  });

  it("sends time left, not a timestamp", () => {
    const frame = JSON.parse(
      encodeAuthRequest({
        id: "a",
        clientName: "Claude",
        clientDomain: null,
        redirectHost: "claude.ai",
        redirectIsLoopback: false,
        expiresInMs: 300000,
      }),
    );
    expect(frame).toMatchObject({ type: "auth_request", expiresInMs: 300000, redirectHost: "claude.ai" });
  });
});

describe("connected agents", () => {
  it("groups grants by client, names them, and orders by recent use", () => {
    const agents = summarizeAgents(
      [
        { id: "g1", clientId: "a", createdAt: 100 },
        { id: "g2", clientId: "a", createdAt: 200 },
        { id: "g3", clientId: "b", createdAt: 150 },
      ],
      new Map([["b", 900_000]]),
      new Map([["a", "Claude"]]),
    );
    expect(agents.map((x) => x.clientId)).toEqual(["b", "a"]);
    expect(agents[1]).toEqual({ clientId: "a", name: "Claude", connectedAt: 200_000, lastUsedAt: null, grants: 2 });
    expect(agents[0]!.name).toBe("b");
  });
});

describe("read link", () => {
  const rpc = (method: string, params?: unknown, id: unknown = 1) => JSON.stringify({ jsonrpc: "2.0", id, method, params });

  it("finds the secret in the path", () => {
    expect(readLinkToken("/r/abc/mcp")).toBe("abc");
    expect(readLinkToken("/r/abc/mcp/")).toBe("abc");
    expect(readLinkToken("/r/abc")).toBeNull();
    expect(readLinkToken("/mcp")).toBeNull();
  });

  it("forwards reads and refuses writes and unknown tools", () => {
    expect(decideReadLink(rpc("tools/call", { name: "read_cypher", arguments: { query: "MATCH (n) RETURN n" } }))).toEqual({ kind: "forward" });
    expect(decideReadLink(rpc("tools/call", { name: "get_schema" }))).toEqual({ kind: "forward" });
    const write = decideReadLink(rpc("tools/call", { name: "propose_write", arguments: { statement: "CREATE (:X)" } }));
    expect(write.kind).toBe("answer");
    expect(write.kind === "answer" && JSON.parse(write.body).error.code).toBe(-32601);
    expect(decideReadLink(rpc("tools/call", { name: "other" })).kind).toBe("answer");
    expect(decideReadLink(JSON.stringify({ jsonrpc: "2.0", method: "notifications/initialized" }))).toEqual({ kind: "accepted" });
  });

  it("needs a secret of at least 16 characters", async () => {
    expect(await readLinkAllowed("short", "short")).toBe(false);
    expect(await readLinkAllowed("x", undefined)).toBe(false);
    expect(await readLinkAllowed("0123456789abcdef", "0123456789abcdef")).toBe(true);
    expect(await readLinkAllowed("0123456789abcdeX", "0123456789abcdef")).toBe(false);
  });
});
