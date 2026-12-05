# Pocket Memory relay

The phone keeps the Relate store. This Worker is a tunnel, not a second database.

A remote MCP client sends JSON-RPC to `POST /mcp` over HTTPS. The Worker forwards that request over the phone's outbound WebSocket and returns the phone's response. The phone's existing MCP handler is what runs `get_schema`, `read_cypher`, and `propose_write`. A write still becomes a proposal. The relay never applies it.

Two secrets, both Wrangler secrets, never committed:

| Secret | Who sends it | Header |
|---|---|---|
| `PHONE_TOKEN` | the phone | `Authorization: Bearer …` on `/phone` and `/snapshot` |
| `CLIENT_TOKEN` | an MCP client | `Authorization: Bearer …` on `POST /mcp` |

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

Edit `account_id` in `wrangler.toml`. Replace `REPLACE_WITH_ACCOUNT_ID` with the account from `npx wrangler whoami`, or delete the line to use the account selected at login.

Deploy the Worker first. `wrangler secret put` updates an existing Worker: when stdin is not a terminal it reads the secret from the pipe, then publishes it. Generate both values on that machine. Do not paste them into a chat or commit them.

```sh
npx wrangler deploy
openssl rand -hex 32 | npx wrangler secret put PHONE_TOKEN
openssl rand -hex 32 | npx wrangler secret put CLIENT_TOKEN
```

Until both secrets exist, `/mcp`, `/phone`, and `/snapshot` are rejected. `GET /` and `GET /status` stay public. The deploy prints the `*.workers.dev` URL. The phone connects to `wss://<that-host>/phone` with `PHONE_TOKEN`. MCP clients POST to `https://<that-host>/mcp` with `CLIENT_TOKEN`.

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
