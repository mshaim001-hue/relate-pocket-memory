# Pocket Memory relay

The phone keeps the Relate store. This Worker is a tunnel, not a second database.

A remote MCP client sends JSON-RPC to `POST /mcp` over HTTPS. The Worker forwards that request over the phone's outbound WebSocket and returns the phone's response. The phone's existing MCP handler is what runs `get_schema`, `read_cypher`, and `propose_write`. A write still becomes a proposal. The relay never applies it.

Two secrets, both Wrangler secrets, never committed:

| Secret | Who sends it | Header |
|---|---|---|
| `PHONE_TOKEN` | the phone | `Authorization: Bearer …` on `/phone`, `/snapshot` and `/agents` |
| `CLIENT_TOKEN` | an MCP client that has no OAuth | `Authorization: Bearer …` on `POST /mcp` |

An agent that supports MCP authorization does not need `CLIENT_TOKEN`. It signs in with OAuth and the owner confirms on the phone. Both kinds of token reach the same `/mcp`.

## Agent sign-in (OAuth)

[`@cloudflare/workers-oauth-provider`](https://github.com/cloudflare/workers-oauth-provider) does the protocol. Its state is in the `OAUTH_KV` namespace. `src/oauth.ts` adds the parts that are specific to this relay.

| Path | What it does |
|---|---|
| `POST /mcp` without a token | `401` with `WWW-Authenticate: Bearer … resource_metadata="https://<host>/.well-known/oauth-protected-resource/mcp"` |
| `/.well-known/oauth-protected-resource` and `…/mcp` | Protected resource metadata (the bare path is an alias) |
| `/.well-known/oauth-authorization-server` | Authorization server metadata |
| `POST /register` | Dynamic client registration |
| `GET /authorize` | No login form. Stores a request, sends `auth_request` to the phone, shows a "Confirm on your phone" page |
| `POST /authorize/wait` | The page polls this. On Allow it issues the code once and answers with the redirect. On Reject or after 5 minutes the redirect carries `error=access_denied` |
| `POST /token` | Code exchange (PKCE S256 only) and refresh. Access token 1 hour, refresh token 30 days, rotated on use |
| `GET /agents`, `POST /agents/revoke` | Phone token only. List agents with their last call, and end one agent's grants |

The resource URL is built from the address the Worker is reached on, so there is nothing to configure after the first deploy.

Phone frames added for this: the relay sends `{"type":"auth_request","id","clientName","clientDomain","redirectHost","redirectIsLoopback","expiresInMs"}` and `{"type":"auth_cancel","id"}`. The phone answers `{"type":"auth_decision","id","decision":"allow"|"deny"}`. A request made while the phone is offline is sent when it reconnects, if it has not expired. At most 5 requests wait at once, so a stranger who registers a client cannot flood the phone.

A token cannot write. The only tools behind `/mcp` are `get_schema`, `read_cypher` and `propose_write`, and the phone still asks before a proposal runs.

## Read link

`POST /r/<READ_LINK_TOKEN>/mcp` is MCP with no sign-in. `READ_LINK_TOKEN` is an optional Wrangler secret of at least 16 characters; without it, or with a wrong value, the path is `404`. `initialize` and `tools/list` are answered by the Worker and list only `get_schema` and `read_cypher`. Those two are forwarded to the phone. Every other tool, including `propose_write`, is refused with a JSON-RPC error. A new secret turns old links off.

`AUTH_REQUEST_TTL_SECONDS` shortens the 5 minutes. Only the tests set it.

## Offline reads are not answered from the snapshot

The phone uploads an AES-GCM snapshot (`X-Snapshot-Format: aes-gcm-v1`) to `PUT /snapshot`. The PhoneSession Durable Object stores those bytes in its SQLite storage as `snapshots/latest.bin`, split into 1 MB chunks because a SQL value is limited to about 2 MB. A body over 20 MB is rejected with `413`. `GET /snapshot` returns the same ciphertext. The Worker does not decrypt it. There is no key binding.

Running `get_schema` or `read_cypher` against that object would require the key in the Worker, which means Cloudflare can read the graph. This relay does not do that. While the phone's socket is down, those tools return a tool error whose text is exactly `phone offline`.

`propose_write` is different. The statement is not executed. The Durable Object stores the JSON-RPC request and the HTTP response is `{"queued":true,"queueId":"…","applied":false}`. When the phone reconnects and sends `{"type":"hello"}`, the object delivers each queued request over the socket. The phone's handler records a proposal for the owner to approve.

`initialize`, `ping`, and `tools/list` are answered by the Worker when the phone is offline, so a client can still open a session and see the three tools. The server name on that path is `pocket-memory-relay`. When the phone is connected, those methods are forwarded too.

The backup key is created in the Android Keystore on the phone and is not exportable. A lost phone cannot decrypt an older snapshot. That is the zero-knowledge tradeoff: the ciphertext survives in the Durable Object, and only that device can read it.

## Deploy

From a machine that has a Cloudflare account. This repository does not run these commands.

```sh
cd relay
npm ci
npx wrangler login
```

`account_id` in `wrangler.toml` is the owner's account. To deploy elsewhere, replace it with the account from `npx wrangler whoami`, or delete the line to use the account selected at login. `wrangler deploy` created the `OAUTH_KV` namespace on the first deploy (the binding has no `id`). To use an existing namespace, run `npx wrangler kv namespace create OAUTH_KV` and put its id in `wrangler.toml`.

The Worker answers on `https://mcp.underdot.net` (a Custom Domain, created by `wrangler deploy`) and on its `*.workers.dev` address. `workers_dev = true` is set on purpose: with `routes` present, Wrangler turns `workers.dev` off otherwise, and the phone uses that address. On `*.workers.dev`, Cloudflare's Browser Integrity Check refuses clients that send `User-Agent: Python-urllib/…` with error 1010, before the Worker runs. On `mcp.underdot.net` a Configuration Rule turns that check off for this host only. Publish links with `mcp.underdot.net`.

Deploy the Worker first. `wrangler secret put` updates an existing Worker: when stdin is not a terminal it reads the secret from the pipe, then publishes it. Generate both values on that machine. Do not paste them into a chat or commit them.

```sh
npx wrangler deploy
openssl rand -hex 32 | npx wrangler secret put PHONE_TOKEN
openssl rand -hex 32 | npx wrangler secret put CLIENT_TOKEN
```

Until both secrets exist, `/mcp`, `/phone`, and `/snapshot` are rejected. `GET /` and `GET /status` stay public. The deploy prints the `*.workers.dev` URL. The phone connects to `wss://<that-host>/phone` with `PHONE_TOKEN`. MCP clients use `https://<that-host>/mcp`: an OAuth agent signs in, and one that was set up with a token sends `CLIENT_TOKEN`.

Before deploying, set `RELAY_COMMIT` in `wrangler.toml` to the output of `git rev-parse HEAD` if the public status page should show that commit. `RELAY_VERSION` is already set. Neither value is a secret.

## Public status

`GET /` is a small HTML page titled `Pocket Memory relay — built on Relate`. `GET /status` is the same report as JSON. Both are unauthenticated. They show that the relay is up, whether the phone socket is open, how many `propose_write` requests are queued, and whether an encrypted snapshot is stored, with its size and upload time. They do not show graph contents, queue bodies, or tokens. The snapshot line is ciphertext metadata only.

For a local tunnel, copy `.dev.vars.example` to `.dev.vars`, fill the two values, and run `npx wrangler dev`. `.dev.vars` is gitignored.

## Phone socket

`GET /phone` with `Upgrade: websocket` and `PHONE_TOKEN`.

The Worker sends `{"type":"welcome","queued":N}`. The phone sends `{"type":"hello"}`. Requests are `{"type":"rpc","id":"…","body":"<json-rpc>"}`. Replies are `{"type":"rpc_result","id":"…","body":"<json-rpc response or empty>"}`. An empty body is a notification and the HTTP response is `202`.

One phone at a time. A new socket replaces the previous one. The Durable Object name is `owner`.

## Checks

```sh
npm test
npm run typecheck
```

`test/oauth.e2e.test.ts` starts `wrangler dev` on a free port with local KV and Durable Object storage, and plays both sides: an agent (register, authorize, token, `/mcp`, refresh) and a phone over the WebSocket (allow, deny, no answer, late connection). It also covers revoking one agent, the old `CLIENT_TOKEN`, and a hostile client name. It needs the `workerd` binary that `npm ci` installs.

To try the real flow by hand: `npx wrangler dev`, then `npx @modelcontextprotocol/inspector`, Streamable HTTP, `http://localhost:8787/mcp`, and connect the phone to the same relay.
