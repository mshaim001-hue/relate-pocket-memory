/// <reference types="node" />
import { createHash, randomBytes } from "node:crypto";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { MockPhone } from "./support/phone";
import { startRelay, type RunningRelay } from "./support/relay";

/**
 * The whole sign-in against the real Worker: discovery, registration,
 * /authorize waiting on a phone, the token endpoint, and /mcp with the result.
 * Requests that wait for the phone expire after 4 seconds here instead of 5 minutes.
 */

let relay: RunningRelay;
let base: string;
const redirectUri = "http://127.0.0.1:9/callback";
const readLinkSecret = "read-link-secret-0123456789";

beforeAll(async () => {
  relay = await startRelay({ AUTH_REQUEST_TTL_SECONDS: "4", READ_LINK_TOKEN: readLinkSecret });
  base = relay.base;
}, 120_000);

afterAll(async () => {
  await relay?.stop();
});

const rpcAnswer = (body: string): string => {
  const request = JSON.parse(body) as { id: unknown };
  return JSON.stringify({
    jsonrpc: "2.0",
    id: request.id,
    result: { content: [{ type: "text", text: "from the phone" }], isError: false },
  });
};

function pkce(): { verifier: string; challenge: string } {
  const verifier = randomBytes(32).toString("base64url");
  return { verifier, challenge: createHash("sha256").update(verifier).digest("base64url") };
}

async function register(name: string): Promise<string> {
  const response = await fetch(`${base}/register`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({
      client_name: name,
      redirect_uris: [redirectUri],
      grant_types: ["authorization_code", "refresh_token"],
      response_types: ["code"],
      token_endpoint_auth_method: "none",
    }),
  });
  expect(response.status).toBe(201);
  const body = (await response.json()) as { client_id: string };
  return body.client_id;
}

function authorizeUrl(clientId: string, challenge: string, state: string, method = "S256"): string {
  const params = new URLSearchParams({
    response_type: "code",
    client_id: clientId,
    redirect_uri: redirectUri,
    code_challenge: challenge,
    code_challenge_method: method,
    state,
    resource: `${base}/mcp`,
  });
  return `${base}/authorize?${params}`;
}

/** What the browser does: open /authorize and read the request id off the wait page. */
async function openAuthorize(clientId: string, challenge: string, state: string): Promise<string> {
  const response = await fetch(authorizeUrl(clientId, challenge, state), { redirect: "manual" });
  expect(response.status).toBe(200);
  const html = await response.text();
  expect(html).toContain("Confirm on your phone");
  const id = /data-id="([0-9a-f]{64})"/.exec(html)?.[1];
  expect(id).toBeDefined();
  return id!;
}

interface Poll {
  status: string;
  redirectTo?: string;
}

async function poll(id: string): Promise<Poll> {
  const response = await fetch(`${base}/authorize/wait`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ id }),
  });
  return (await response.json()) as Poll;
}

async function pollUntilAnswered(id: string, limitMs = 10_000): Promise<Poll> {
  const stop = Date.now() + limitMs;
  for (;;) {
    const result = await poll(id);
    if (result.status !== "pending") return result;
    if (Date.now() > stop) throw new Error("still pending");
    await new Promise((r) => setTimeout(r, 250));
  }
}

async function exchange(clientId: string, code: string, verifier: string): Promise<Response> {
  return fetch(`${base}/token`, {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "authorization_code",
      code,
      redirect_uri: redirectUri,
      client_id: clientId,
      code_verifier: verifier,
      resource: `${base}/mcp`,
    }),
  });
}

function mcp(token: string | null, method: string, params?: unknown, id = 1): Promise<Response> {
  const headers: Record<string, string> = {
    "content-type": "application/json",
    accept: "application/json, text/event-stream",
  };
  if (token != null) headers.authorization = `Bearer ${token}`;
  return fetch(`${base}/mcp`, {
    method: "POST",
    headers,
    body: JSON.stringify({ jsonrpc: "2.0", id, method, params }),
  });
}

interface Tokens {
  access_token: string;
  refresh_token: string;
  expires_in: number;
}

/** register, authorize, allow on the phone, exchange the code. */
async function signIn(phone: MockPhone, name: string): Promise<{ clientId: string; tokens: Tokens }> {
  const clientId = await register(name);
  const { verifier, challenge } = pkce();
  const id = await openAuthorize(clientId, challenge, "state-" + name);
  const asked = await phone.next((f) => f.type === "auth_request" && f.id === id);
  expect(asked.clientName).toBe(name);
  phone.send({ type: "auth_decision", id, decision: "allow" });
  const answer = await pollUntilAnswered(id);
  expect(answer.status).toBe("approved");
  const redirect = new URL(answer.redirectTo!);
  expect(redirect.searchParams.get("state")).toBe("state-" + name);
  const code = redirect.searchParams.get("code")!;
  expect(code).toBeTruthy();
  const response = await exchange(clientId, code, verifier);
  expect(response.status).toBe(200);
  return { clientId, tokens: (await response.json()) as Tokens };
}

describe("discovery", () => {
  it("answers /mcp without a token with a 401 that points at the metadata", async () => {
    const response = await mcp(null, "tools/list");
    expect(response.status).toBe(401);
    const challenge = response.headers.get("www-authenticate") ?? "";
    expect(challenge).toMatch(/^Bearer /);
    const metadataUrl = /resource_metadata="([^"]+)"/.exec(challenge)?.[1];
    expect(metadataUrl).toBe(`${base}/.well-known/oauth-protected-resource/mcp`);
    const metadata = (await (await fetch(metadataUrl!)).json()) as {
      resource: string;
      authorization_servers: string[];
    };
    expect(metadata.resource).toBe(`${base}/mcp`);
    expect(metadata.authorization_servers).toContain(base);
  });

  it("serves the authorization server metadata with S256 only", async () => {
    const response = await fetch(`${base}/.well-known/oauth-authorization-server`);
    expect(response.status).toBe(200);
    const meta = (await response.json()) as Record<string, unknown>;
    expect(meta.issuer).toBe(base);
    expect(meta.authorization_endpoint).toBe(`${base}/authorize`);
    expect(meta.token_endpoint).toBe(`${base}/token`);
    expect(meta.registration_endpoint).toBe(`${base}/register`);
    expect(meta.code_challenge_methods_supported).toEqual(["S256"]);
    expect(meta.grant_types_supported).toEqual(expect.arrayContaining(["authorization_code", "refresh_token"]));
  });

  it("also answers at the bare protected-resource path", async () => {
    const response = await fetch(`${base}/.well-known/oauth-protected-resource`);
    expect(response.status).toBe(200);
    const meta = (await response.json()) as { resource: string };
    expect(meta.resource).toBe(`${base}/mcp`);
  });
});

describe("the old CLIENT_TOKEN", () => {
  it("still works on /mcp while the phone is offline, and a write is only queued", async () => {
    const list = await mcp(relay.clientToken, "tools/list");
    expect(list.status).toBe(200);
    const tools = ((await list.json()) as { result: { tools: { name: string }[] } }).result.tools;
    expect(tools.map((t) => t.name)).toEqual(["get_schema", "read_cypher", "propose_write"]);

    const write = await mcp(relay.clientToken, "tools/call", {
      name: "propose_write",
      arguments: { statement: "CREATE (:Topic {name:'x'})" },
    }, 2);
    const result = ((await write.json()) as { result: { content: { text: string }[] } }).result;
    expect(JSON.parse(result.content[0]!.text)).toMatchObject({ queued: true, applied: false });
  });

  it("rejects a wrong token", async () => {
    const response = await mcp("not-the-token", "tools/list");
    expect(response.status).toBe(401);
  });
});

describe("sign-in confirmed on the phone", () => {
  let phone: MockPhone;
  let clientId: string;
  let tokens: Tokens;

  beforeAll(async () => {
    phone = await MockPhone.connect(base, relay.phoneToken, rpcAnswer);
  });
  afterAll(() => phone.close());

  it("runs register, authorize, approve, token and an /mcp call", async () => {
    ({ clientId, tokens } = await signIn(phone, "Test Agent"));
    expect(tokens.expires_in).toBe(3600);
    expect(tokens.refresh_token).toBeTruthy();

    const response = await mcp(tokens.access_token, "tools/call", { name: "get_schema", arguments: {} });
    expect(response.status).toBe(200);
    const body = (await response.json()) as { result: { content: { text: string }[] } };
    expect(body.result.content[0]!.text).toBe("from the phone");
  });

  it("issues a code only once", async () => {
    const other = await register("Once");
    const { verifier, challenge } = pkce();
    const id = await openAuthorize(other, challenge, "s1");
    await phone.next((f) => f.type === "auth_request" && f.id === id);
    phone.send({ type: "auth_decision", id, decision: "allow" });
    const first = await pollUntilAnswered(id);
    expect(first.status).toBe("approved");
    expect((await poll(id)).status).toBe("consumed");
    const code = new URL(first.redirectTo!).searchParams.get("code")!;
    expect((await exchange(other, code, "wrong-" + verifier)).status).toBe(400);
  });

  it("refreshes the access token and rotates the refresh token", async () => {
    const response = await fetch(`${base}/token`, {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({
        grant_type: "refresh_token",
        refresh_token: tokens.refresh_token,
        client_id: clientId,
      }),
    });
    expect(response.status).toBe(200);
    const next = (await response.json()) as Tokens;
    expect(next.access_token).not.toBe(tokens.access_token);
    expect(next.refresh_token).not.toBe(tokens.refresh_token);
    tokens = next;
    expect((await mcp(tokens.access_token, "ping")).status).toBe(200);
  });

  it("lists the agent with its last use, and only for the phone token", async () => {
    expect((await fetch(`${base}/agents`)).status).toBe(401);
    const asClient = await fetch(`${base}/agents`, { headers: { authorization: `Bearer ${relay.clientToken}` } });
    expect(asClient.status).toBe(401);
    const asOauth = await fetch(`${base}/agents`, { headers: { authorization: `Bearer ${tokens.access_token}` } });
    expect(asOauth.status).toBe(401);

    const response = await fetch(`${base}/agents`, { headers: { authorization: `Bearer ${relay.phoneToken}` } });
    expect(response.status).toBe(200);
    const { agents } = (await response.json()) as {
      agents: { clientId: string; name: string; lastUsedAt: number | null; connectedAt: number }[];
    };
    const mine = agents.find((a) => a.clientId === clientId);
    expect(mine?.name).toBe("Test Agent");
    expect(mine?.lastUsedAt).toBeGreaterThan(Date.now() - 60_000);
    expect(mine?.connectedAt).toBeGreaterThan(Date.now() - 60_000);
  });

  it("returns access_denied when the phone says no", async () => {
    const denied = await register("Nope");
    const { challenge } = pkce();
    const id = await openAuthorize(denied, challenge, "deny-state");
    await phone.next((f) => f.type === "auth_request" && f.id === id);
    phone.send({ type: "auth_decision", id, decision: "deny" });
    const answer = await pollUntilAnswered(id);
    expect(answer.status).toBe("denied");
    const redirect = new URL(answer.redirectTo!);
    expect(redirect.searchParams.get("error")).toBe("access_denied");
    expect(redirect.searchParams.get("state")).toBe("deny-state");
    expect(redirect.searchParams.get("code")).toBeNull();
  });

  it("expires a request nobody answers, and tells the phone to drop the card", async () => {
    const quiet = await register("Quiet");
    const { challenge } = pkce();
    const id = await openAuthorize(quiet, challenge, "late-state");
    await phone.next((f) => f.type === "auth_request" && f.id === id);
    const started = Date.now();
    const answer = await pollUntilAnswered(id);
    expect(answer.status).toBe("expired");
    expect(Date.now() - started).toBeGreaterThan(2000);
    const redirect = new URL(answer.redirectTo!);
    expect(redirect.searchParams.get("error")).toBe("access_denied");
    expect(redirect.searchParams.get("code")).toBeNull();
    await phone.next((f) => f.type === "auth_cancel" && f.id === id);
    // A late answer does not turn into a grant.
    phone.send({ type: "auth_decision", id, decision: "allow" });
    await phone.next((f) => f.type === "auth_cancel" && f.id === id);
  });

  it("refuses a sixth waiting request", async () => {
    const ids: string[] = [];
    for (let i = 0; i < 5; i++) {
      const client = await register(`Many ${i}`);
      ids.push(await openAuthorize(client, pkce().challenge, `m${i}`));
    }
    const extra = await register("Many 6");
    const response = await fetch(authorizeUrl(extra, pkce().challenge, "m6"), { redirect: "manual" });
    expect(response.status).toBe(429);
    for (const id of ids) {
      phone.send({ type: "auth_decision", id, decision: "deny" });
      expect((await pollUntilAnswered(id)).status).toBe("denied");
    }
  });

  it("revokes one agent and leaves the others and the old token alone", async () => {
    const second = await signIn(phone, "Second Agent");
    const revoke = await fetch(`${base}/agents/revoke`, {
      method: "POST",
      headers: { authorization: `Bearer ${relay.phoneToken}`, "content-type": "application/json" },
      body: JSON.stringify({ clientId }),
    });
    expect(revoke.status).toBe(200);
    expect(((await revoke.json()) as { revoked: number }).revoked).toBeGreaterThan(0);

    expect((await mcp(tokens.access_token, "ping")).status).toBe(401);
    const refresh = await fetch(`${base}/token`, {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({
        grant_type: "refresh_token",
        refresh_token: tokens.refresh_token,
        client_id: clientId,
      }),
    });
    expect(refresh.status).toBe(400);

    expect((await mcp(second.tokens.access_token, "ping")).status).toBe(200);
    expect((await mcp(relay.clientToken, "ping")).status).toBe(200);
    const listed = await fetch(`${base}/agents`, { headers: { authorization: `Bearer ${relay.phoneToken}` } });
    const names = ((await listed.json()) as { agents: { name: string }[] }).agents.map((a) => a.name);
    expect(names).toContain("Second Agent");
    expect(names).not.toContain("Test Agent");
  });
});

describe("requests that need care", () => {
  it("does not accept plain PKCE", async () => {
    const client = await register("Plain");
    const response = await fetch(authorizeUrl(client, "challenge", "p", "plain"), { redirect: "manual" });
    // The redirect URI is registered, so the error goes back to the client.
    expect(response.status).toBe(302);
    expect(new URL(response.headers.get("location")!).searchParams.get("error")).toBe("invalid_request");
  });

  it("does not redirect to a URI the client did not register", async () => {
    const client = await register("Bad redirect");
    const params = new URLSearchParams({
      response_type: "code",
      client_id: client,
      redirect_uri: "http://127.0.0.1:9/elsewhere",
      code_challenge: pkce().challenge,
      code_challenge_method: "S256",
      resource: `${base}/mcp`,
    });
    const response = await fetch(`${base}/authorize?${params}`, { redirect: "manual" });
    expect(response.status).toBe(400);
    expect(response.headers.get("location")).toBeNull();
  });

  it("escapes a hostile client name on the wait page", async () => {
    const client = await register(`<img src=x onerror=alert(1)>`);
    const response = await fetch(authorizeUrl(client, pkce().challenge, "x"), { redirect: "manual" });
    const html = await response.text();
    expect(html).not.toContain("<img src=x");
    expect(html).toContain("&lt;img src=x");
    expect(response.headers.get("content-security-policy")).toContain("script-src 'nonce-");
    expect(response.headers.get("x-frame-options")).toBe("DENY");
  });

  it("delivers a request to a phone that connects later", async () => {
    const client = await register("Late phone");
    const id = await openAuthorize(client, pkce().challenge, "late");
    const phone = await MockPhone.connect(base, relay.phoneToken, rpcAnswer);
    try {
      const asked = await phone.next((f) => f.type === "auth_request" && f.id === id);
      expect(asked.clientName).toBe("Late phone");
      expect(asked.expiresInMs).toBeLessThanOrEqual(4000);
      phone.send({ type: "auth_decision", id, decision: "deny" });
      expect((await pollUntilAnswered(id)).status).toBe("denied");
    } finally {
      phone.close();
    }
  });
});

describe("read link", () => {
  const call = (path: string, method: string, params?: unknown) =>
    fetch(`${base}${path}`, {
      method: "POST",
      headers: { "content-type": "application/json", accept: "application/json, text/event-stream" },
      body: JSON.stringify({ jsonrpc: "2.0", id: 7, method, params }),
    });
  const link = `/r/${readLinkSecret}/mcp`;

  it("opens a session and lists only the read tools, with no sign-in", async () => {
    const init = await call(link, "initialize", { protocolVersion: "2025-03-26", capabilities: {}, clientInfo: { name: "t", version: "1" } });
    expect(init.status).toBe(200);
    expect(((await init.json()) as { result: { serverInfo: { name: string } } }).result.serverInfo.name).toBe("pocket-memory-read");
    const list = await call(link, "tools/list");
    const tools = ((await list.json()) as { result: { tools: { name: string }[] } }).result.tools;
    expect(tools.map((t) => t.name)).toEqual(["get_schema", "read_cypher"]);
  });

  it("reads through the phone and refuses propose_write", async () => {
    let seen = "";
    const phone = await MockPhone.connect(base, relay.phoneToken, (body) => {
      seen = body;
      return rpcAnswer(body);
    });
    try {
      const read = await call(link, "tools/call", { name: "read_cypher", arguments: { query: "MATCH (n) RETURN n" } });
      const text = ((await read.json()) as { result: { content: { text: string }[] } }).result.content[0]!.text;
      expect(text).toBe("from the phone");
      seen = "";
      const write = await call(link, "tools/call", { name: "propose_write", arguments: { statement: "CREATE (:X)" } });
      expect(((await write.json()) as { error: { message: string } }).error.message).toContain("read-only");
      await new Promise((r) => setTimeout(r, 300));
      expect(seen).toBe("");
    } finally {
      phone.close();
    }
  });

  it("answers 404 for a wrong secret", async () => {
    expect((await call("/r/wrong-secret-0123456789/mcp", "tools/list")).status).toBe(404);
  });
});
