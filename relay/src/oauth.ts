import {
  AuthorizationError,
  OAuthProvider,
  authorizationErrorRedirect,
  type AuthRequest,
  type GrantSummary,
  type OAuthHelpers,
} from "@cloudflare/workers-oauth-provider";
import { AGENT_HEADER, OWNER, summarizeAgents, type GrantFacts } from "./agents";
import { authorized, secretForPath, tokensEqual } from "./auth";
import { isRequestId } from "./authRequests";
import { pageHeaders, randomNonce, renderErrorPage, renderWaitPage } from "./pages";
import { decideReadLink, readLinkAllowed, readLinkToken } from "./readLink";
import { renderPublicStatus, statusFormat } from "./status";

/**
 * Sign-in for agents, by the MCP authorization standard (OAuth 2.1 with PKCE
 * and dynamic client registration).
 *
 * The library does the protocol: discovery documents, `/register`, `/token`,
 * refresh tokens, the 401 challenge on `/mcp`. This file supplies what is ours:
 *
 *  - `/authorize` has no login form. It stores a request, sends it to the
 *    phone, and shows a page that waits for the answer.
 *  - `/mcp` also accepts the old static CLIENT_TOKEN.
 *  - Connected agents can be listed and revoked one at a time, by the phone.
 *
 * An OAuth token reaches the same `/mcp` as before: get_schema, read_cypher and
 * propose_write. There is no tool that writes directly, so a token cannot write
 * without the owner's approval on the phone.
 */

export const MCP_PATH = "/mcp";
const ACCESS_TOKEN_TTL_SECONDS = 60 * 60;
const REFRESH_TOKEN_TTL_SECONDS = 30 * 24 * 60 * 60;
const INTERNAL = "https://pocket-memory.internal";
/** More origins than this means something is wrong. Start over rather than grow. */
const MAX_PROVIDERS = 8;

const providers = new Map<string, OAuthProvider<Env>>();

/**
 * The library needs the resource URL (the public `/mcp` address) when it is
 * built. The relay does not know its own host until it is deployed, so one
 * provider is built per origin the Worker is reached on. Storage is shared.
 */
export function providerFor(origin: string): OAuthProvider<Env> {
  const existing = providers.get(origin);
  if (existing != null) return existing;
  if (providers.size >= MAX_PROVIDERS) providers.clear();
  const created = createProvider(origin);
  providers.set(origin, created);
  return created;
}

function createProvider(origin: string): OAuthProvider<Env> {
  const resource = `${origin}${MCP_PATH}`;
  return new OAuthProvider<Env>({
    apiRoute: MCP_PATH,
    apiHandler: { fetch: mcpFetch },
    defaultHandler: { fetch: relayFetch },
    authorizeEndpoint: "/authorize",
    tokenEndpoint: "/token",
    clientRegistrationEndpoint: "/register",
    accessTokenTTL: ACCESS_TOKEN_TTL_SECONDS,
    refreshTokenTTL: REFRESH_TOKEN_TTL_SECONDS,
    resourceMetadata: { resource, resource_name: "Pocket Memory" },
    resolveExternalToken: async ({ token, env }) => {
      // The old static token keeps working so an agent that was set up with it does not break.
      if (!(await tokensEqual(token, env.CLIENT_TOKEN))) return null;
      return { props: { legacy: true }, audience: resource };
    },
  });
}

function ownerStub(env: Env) {
  return env.PHONE_SESSION.get(env.PHONE_SESSION.idFromName("owner"));
}

/** `/mcp` after the token was accepted, whichever kind of token it was. */
async function mcpFetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
  if (request.method !== "POST") {
    return new Response("method not allowed", { status: 405, headers: { allow: "POST" } });
  }
  const props = (ctx as { props?: { clientId?: unknown } }).props;
  const headers = new Headers(request.headers);
  // The bearer token stops here. Whatever the caller put in the agent header is replaced.
  headers.delete("authorization");
  headers.delete(AGENT_HEADER);
  if (typeof props?.clientId === "string") headers.set(AGENT_HEADER, props.clientId);
  return ownerStub(env).fetch(new Request(request, { headers }));
}

/** Everything that is not `/mcp`, the token endpoint, registration or discovery. */
async function relayFetch(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const page = statusFormat(request.method, url.pathname);
  if (page != null) {
    return renderPublicStatus(
      async () => {
        const response = await ownerStub(env).fetch(`${INTERNAL}/session-status`);
        if (!response.ok) return null;
        return response.json();
      },
      page,
      env.RELAY_VERSION,
      env.RELAY_COMMIT,
    );
  }
  const linkToken = readLinkToken(url.pathname);
  if (linkToken != null) return readLinkFetch(request, env, linkToken);
  if (url.pathname === "/authorize") {
    return request.method === "GET" ? beginAuthorize(request, env) : methodNotAllowed("GET");
  }
  if (url.pathname === "/authorize/wait") {
    return request.method === "POST" ? pollAuthorize(request, env) : methodNotAllowed("POST");
  }
  if (url.pathname === "/agents" || url.pathname === "/agents/revoke") {
    return agentsFetch(request, env, url.pathname);
  }
  const secretName = secretForPath(url.pathname);
  if (secretName !== "PHONE_TOKEN" || !phoneMethodAllowed(request.method, url.pathname)) {
    return new Response("not found", { status: 404 });
  }
  if (!(await authorized(request, env.PHONE_TOKEN))) {
    return new Response("unauthorized", { status: 401 });
  }
  return ownerStub(env).fetch(request);
}

/** `/r/<secret>/mcp`: read the whole graph with only the link. See readLink.ts. */
async function readLinkFetch(request: Request, env: Env, token: string): Promise<Response> {
  if (!(await readLinkAllowed(token, env.READ_LINK_TOKEN))) {
    return new Response("not found", { status: 404 });
  }
  if (request.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: readLinkCors() });
  }
  if (request.method !== "POST") {
    return new Response("method not allowed", { status: 405, headers: { allow: "POST", ...readLinkCors() } });
  }
  const body = await request.text();
  const decision = decideReadLink(body);
  if (decision.kind === "accepted") return new Response(null, { status: 202, headers: readLinkCors() });
  if (decision.kind === "answer") {
    return new Response(decision.body, {
      status: 200,
      headers: { "content-type": "application/json", ...readLinkCors() },
    });
  }
  const forwarded = await ownerStub(env).fetch(`${INTERNAL}/mcp`, {
    method: "POST",
    headers: { "content-type": "application/json", [AGENT_HEADER]: "read-link" },
    body,
  });
  const headers = new Headers(forwarded.headers);
  for (const [key, value] of Object.entries(readLinkCors())) headers.set(key, value);
  return new Response(forwarded.body, { status: forwarded.status, headers });
}

function readLinkCors(): Record<string, string> {
  return {
    "access-control-allow-origin": "*",
    "access-control-allow-methods": "POST, OPTIONS",
    "access-control-allow-headers": "content-type, accept, mcp-protocol-version, mcp-session-id",
    "cache-control": "no-store",
  };
}

function phoneMethodAllowed(method: string, pathname: string): boolean {
  if (pathname === "/phone") return method === "GET";
  if (pathname === "/snapshot") return method === "PUT" || method === "GET";
  return false;
}

function methodNotAllowed(allow: string): Response {
  return new Response("method not allowed", { status: 405, headers: { allow } });
}

/** An error the browser is shown. Nothing here redirects, so nothing here can be abused to. */
function errorPage(status: number, title: string, detail: string): Response {
  const nonce = randomNonce();
  return new Response(renderErrorPage(title, detail, nonce), { status, headers: pageHeaders(nonce) });
}

/**
 * GET /authorize. The library validates the client, redirect URI and PKCE. If
 * that passes, the request goes to the phone and the browser waits.
 */
async function beginAuthorize(request: Request, env: Env): Promise<Response> {
  let authRequest: AuthRequest;
  let details: Awaited<ReturnType<OAuthHelpers["describeConsent"]>>;
  try {
    authRequest = await env.OAUTH_PROVIDER.parseAuthRequest(request);
    details = await env.OAUTH_PROVIDER.describeConsent(authRequest);
  } catch (err) {
    if (err instanceof AuthorizationError) {
      // `redirectTo` exists only after the client and its exact redirect URI were validated.
      if (err.redirectTo != null) {
        return new Response(null, { status: 302, headers: { location: err.redirectTo, "cache-control": "no-store" } });
      }
      return errorPage(400, "This sign-in link is not valid", err.description);
    }
    console.log(JSON.stringify({ event: "authorize_failed", error: err instanceof Error ? err.name : "unknown" }));
    return errorPage(400, "This sign-in link is not valid", "The client could not be checked.");
  }
  const created = await ownerStub(env).fetch(`${INTERNAL}/auth/create`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({
      authRequest,
      client: {
        clientName: details.clientName,
        clientDomain: details.clientDomain ?? null,
        redirectHost: details.redirectHost,
        redirectIsLoopback: details.redirectIsLoopback,
      },
    }),
  });
  if (created.status === 429) {
    return errorPage(
      429,
      "Too many requests are waiting",
      "Answer them on the phone or wait for them to expire, then start again.",
    );
  }
  if (!created.ok) {
    return errorPage(502, "The relay could not ask your phone", "Try again in a moment.");
  }
  const { id, expiresInMs } = (await created.json()) as { id: string; expiresInMs: number };
  const nonce = randomNonce();
  const body = renderWaitPage(
    {
      clientName: details.clientName,
      redirectHost: details.redirectHost,
      redirectIsLoopback: details.redirectIsLoopback,
      requestId: id,
      expiresInMs,
    },
    nonce,
  );
  return new Response(body, { status: 200, headers: pageHeaders(nonce) });
}

interface PollResult {
  status: "pending" | "approved" | "denied" | "expired" | "consumed" | "unknown";
  authRequest?: AuthRequest;
}

/**
 * POST /authorize/wait. The wait page asks here. When the phone has allowed
 * the request this issues the authorization code, once, and answers with the
 * client's redirect URL.
 */
async function pollAuthorize(request: Request, env: Env): Promise<Response> {
  const input = (await request.json().catch(() => null)) as { id?: unknown } | null;
  const id = input?.id;
  if (!isRequestId(id)) return noStoreJson({ status: "unknown" });
  const response = await ownerStub(env).fetch(`${INTERNAL}/auth/poll`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ id }),
  });
  if (!response.ok) return noStoreJson({ status: "error" }, 502);
  const result = (await response.json()) as PollResult;
  const authRequest = result.authRequest;
  if (result.status === "approved" && authRequest != null) {
    try {
      const { redirectTo } = await env.OAUTH_PROVIDER.completeAuthorization({
        request: authRequest,
        userId: OWNER,
        metadata: {},
        scope: authRequest.scope,
        props: { userId: OWNER, clientId: authRequest.clientId },
      });
      return noStoreJson({ status: "approved", redirectTo });
    } catch (err) {
      console.log(JSON.stringify({ event: "complete_failed", error: err instanceof Error ? err.name : "unknown" }));
      return noStoreJson({ status: "error" }, 500);
    }
  }
  if (result.status === "denied" && authRequest != null) {
    return noStoreJson({
      status: "denied",
      redirectTo: authorizationErrorRedirect(authRequest, "access_denied", "The owner denied this request on the phone."),
    });
  }
  if (result.status === "expired" && authRequest != null) {
    return noStoreJson({
      status: "expired",
      redirectTo: authorizationErrorRedirect(authRequest, "access_denied", "No answer on the phone in time."),
    });
  }
  return noStoreJson({ status: result.status });
}

function noStoreJson(body: unknown, status = 200): Response {
  return Response.json(body, { status, headers: { "cache-control": "no-store" } });
}

/** All grants of the owner, across pages. */
async function ownerGrants(oauth: OAuthHelpers): Promise<GrantSummary[]> {
  const grants: GrantSummary[] = [];
  let cursor: string | undefined;
  do {
    const page = await oauth.listUserGrants(OWNER, { limit: 100, cursor });
    grants.push(...page.items);
    cursor = page.cursor;
  } while (cursor != null);
  return grants;
}

/**
 * The phone's view of connected agents. Both routes need the phone token.
 *
 * GET  /agents          -> { agents: [{ clientId, name, connectedAt, lastUsedAt, grants }] }
 * POST /agents/revoke   -> { clientId } ends every grant of that client
 */
async function agentsFetch(request: Request, env: Env, pathname: string): Promise<Response> {
  const wantMethod = pathname === "/agents" ? "GET" : "POST";
  if (request.method !== wantMethod) return methodNotAllowed(wantMethod);
  if (!(await authorized(request, env.PHONE_TOKEN))) {
    return new Response("unauthorized", { status: 401 });
  }
  const oauth = env.OAUTH_PROVIDER;
  const grants = await ownerGrants(oauth);
  if (pathname === "/agents") {
    const usage = await usageByClient(env);
    const names = new Map<string, string>();
    for (const clientId of new Set(grants.map((grant) => grant.clientId))) {
      const client = await oauth.lookupClient(clientId).catch(() => null);
      if (client?.clientName) names.set(clientId, client.clientName);
    }
    const facts: GrantFacts[] = grants.map((g) => ({ id: g.id, clientId: g.clientId, createdAt: g.createdAt }));
    return noStoreJson({ agents: summarizeAgents(facts, usage, names) });
  }
  const input = (await request.json().catch(() => null)) as { clientId?: unknown } | null;
  const clientId = input?.clientId;
  if (typeof clientId !== "string" || clientId.length === 0) {
    return new Response("bad request", { status: 400 });
  }
  const mine = grants.filter((grant) => grant.clientId === clientId);
  for (const grant of mine) await oauth.revokeGrant(grant.id, OWNER);
  await ownerStub(env).fetch(`${INTERNAL}/agent-usage/forget`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ clientId }),
  });
  console.log(JSON.stringify({ event: "agent_revoked", grants: mine.length }));
  return noStoreJson({ revoked: mine.length });
}

async function usageByClient(env: Env): Promise<Map<string, number>> {
  const response = await ownerStub(env).fetch(`${INTERNAL}/agent-usage`);
  const map = new Map<string, number>();
  if (!response.ok) return map;
  const body = (await response.json()) as { usage?: { clientId: string; lastUsedAt: number }[] };
  for (const row of body.usage ?? []) map.set(row.clientId, row.lastUsedAt);
  return map;
}
