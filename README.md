# Pocket Memory, built on Relate

Your agents' memory, on your phone: a [Relate](https://github.com/relatedb/relate) graph that any MCP agent can read and can change only with your approval.

Pocket Memory is an independent hackathon project built with Relate. It is not made or endorsed by Neo4j.

## Use case

AI assistants usually keep your memory on the vendor's side, and an agent with write access can change it without you noticing. Pocket Memory keeps one personal knowledge graph on **your phone**. Any agent that speaks MCP can read it. An agent cannot write to it directly: it can only *propose* a write, and you approve or reject the proposal on the phone. Because the memory belongs to you and not to one assistant, you do not depend on any single AI agent. You can see everything saved, keep it with you, and if an agent stops working for you — whether it hits a limit or you simply want a different one — you revoke its access, switch agents, and give the new one the exact same memory. The graph is schema-free and works for any personal or work context (projects, contacts, decisions, notes); in the demo, it tracks AI hackathons and posts for my English Telegram channel [Harness First](https://t.me/harnessfirst) as one concrete example.

Example relationships from the demo graph (any node labels and edges work):

- which **platform** a **channel** lives on, which **post** was published where, and which **hackathon** a post is about;
- which **agent** found a hackathon (`(:Agent)-[:FOUND]->(:Hackathon)`);
- which **write an agent proposed**, why, and what was decided. Each proposal is a `(:Change)` node that stores the agent, the reason, the statement and the status. A remembered "Always allow" is a `(:Rule)` node linked to the `(:Change)` that created it (`CREATED_FROM`), and auto-approved changes link to their rule (`APPROVED_BY`).

## How it uses Relate

- **Mode: single file.** The phone keeps the whole memory in `pocket.rl` in the app's private files directory (`/data/user/0/dev.underdot.pocketmemory/files/pocket.rl`).
- **Why this mode:** one file is the whole memory. A backup is a copy of the file, and moving the memory to another assistant means moving the file. Relate runs embedded in the app, so there is no database server on the phone.
- **What the graph models:** content nodes such as `Platform`, `Channel`, `Post` and `Hackathon`, and `Agent` nodes, plus the approval record `Change` and `Rule`. The graph screen hides `Change` and `Rule`. Labels and relationships are the questions the app asks, not a JSON blob behind a repository interface.
- **Relate features used:** the embedded engine through the Java client (JNA) and a native `librelate_ffi.so` for Android arm64-v8a; Cypher for reads and writes; `Connection.classify` to tell `READ` statements from everything else; transactions (`begin` / `commit`, rollback on failure) to apply an approved write.
- **Upstream code:** the Relate engine and the Java client sources come from https://github.com/relatedb/relate at commit `787c69e99e4f323b7abe79de79ccd066aa63cd54` (the 1.5.1 client sources), under Apache-2.0. There is no published Android AAR, so `scripts/build-relate-android.sh` builds `librelate_ffi.so` with cargo-ndk and NDK r28 (16 KB alignment is checked) and stages the Java client.

## Architecture

```
 Agent (any MCP client: Claude, Codex, ChatGPT connectors, MCP Inspector ...)
        | HTTPS  POST /mcp   (OAuth 2.1 + PKCE, or a read-only link)
        v
 Cloudflare Worker + Durable Object   (relay: a tunnel, not a database)
        ^  outbound WebSocket, dialled by the phone
        |
 Phone: foreground service -> Kotlin MCP server
            get_schema      -> Relate
            read_cypher     -> run only if classified READ, otherwise refuse
            propose_write   -> (:Change {status: "pending"}) -> Approvals screen
                               Allow / Always allow for similar writes / Reject
                               Allow -> transaction -> Relate store pocket.rl
```

- The relay forwards JSON-RPC to the phone over the phone's outbound WebSocket. It never applies a write, and it holds only an AES-GCM encrypted snapshot made with a non-exportable Android Keystore key, which the Worker cannot decrypt.
- While the phone is offline, `get_schema` and `read_cypher` return `phone offline`. `propose_write` is queued and delivered to the phone when it reconnects, where it becomes a proposal.
- A connected agent can read the graph and propose changes. It cannot write.

## Setup and run

Prerequisites: JDK 21, Android SDK 35, Android NDK `28.2.13676358`, rustup (the script installs Rust 1.99.1 and cargo-ndk 4.1.2). The app targets Android 8+ (`minSdk` 26), `arm64-v8a`.

### 1. Build and install the app

```sh
export ANDROID_HOME="$HOME/android-sdk"   # or the SDK you already have
bash scripts/build-relate-android.sh      # clones Relate, builds librelate_ffi.so, stages the Java client
cd android && ./gradlew :mcp:test assembleDebug
# APK: android/app/build/outputs/apk/debug/app-debug.apk
```

`SKIP_NATIVE=1 bash scripts/build-relate-android.sh` stages only the Java client. Without the native library the app logs that Relate did not open and uses an in-memory graph, which is only a stub. GitHub Actions (`.github/workflows/debug-apk.yml`) runs the same build and uploads the APK as the `pocket-memory-debug-apk` artifact.

The first launch seeds a small demo graph (platforms, channels, posts and a hackathon) when the store is empty.

### 2. Deploy the relay (your own Cloudflare account)

```sh
cd relay
npm ci
npx wrangler login
npx wrangler deploy
openssl rand -hex 32 | npx wrangler secret put PHONE_TOKEN
openssl rand -hex 32 | npx wrangler secret put CLIENT_TOKEN
```

Before deploying, set `account_id` and the custom-domain route in `relay/wrangler.toml` for your own account and zone, or remove the route to use the `*.workers.dev` address. Then open the app, go to Settings, enter your relay URL and the phone token, and tap Connect. The full endpoint list and notes are in [`relay/README.md`](relay/README.md). A public status page is served at the relay root and as `/status`; it shows whether the relay is up and whether the phone is connected, and no graph contents.

### 3. Connect an agent

Give the agent the relay address with `/mcp` at the end, for example `https://<your-relay-host>/mcp`.

A live relay is running at `https://mcp.underdot.net/mcp` (public status page: https://mcp.underdot.net/). It uses standard MCP OAuth with no keys in this repo: connecting triggers a consent card on the author's phone (access requires the phone to be online and approved). For independent testing, deploy your own relay in step 2.

- Claude: Settings, Connectors, Add custom connector.
- Codex: `codex mcp add pocket-memory --url https://<your-relay-host>/mcp`
- MCP Inspector: `npx @modelcontextprotocol/inspector`, transport Streamable HTTP.

The agent opens a browser page that says **Confirm on your phone**. The phone shows a consent card, **Allow** or **Reject**; an unanswered request expires after 5 minutes. On Allow the agent gets a token (1 hour, renewed by a 30-day refresh token). Settings, **Connected agents** lists each agent and lets you disconnect one without touching the others.

### 4. See a write go through the gate

From the connected agent, call `propose_write` with a Cypher statement and a reason. The phone shows it on **Approvals**. **Allow** applies it inside a transaction, **Reject** drops it, and **Always allow for similar writes** also stores a rule for later writes with the same shape (operations, labels and relationship types, not the literal values). DELETE and DETACH DELETE are never auto-approved. The **Rules** screen lists the rules with a Revoke button. Then `read_cypher` shows the result.

### Seeing the graph without a phone

The persistent store lives on the phone, and the demo video shows it there. The repo does not contain a copy of a store. To look at a store file you copied from a phone, use the Relate CLI (install from https://relatedb.ai/docs/get-started/install):

```sh
relate -d pocket.rl "MATCH (n) RETURN labels(n) AS labels, count(*) AS n"
```

## Where the data lives

- On the phone: `pocket.rl`, a single-file Relate store in the app's private files directory.
- In the relay: only the AES-GCM encrypted snapshot in the Durable Object. The relay has no key for it.
- In this repository: the seed data of the first-launch demo graph is in `android/mcp/src/main/kotlin/dev/underdot/pocketmemory/data/DemoGraph.kt`. There is no store file in the repo.

## Security model

- Agents read freely and can only propose writes. The approval screen is the only path that runs a write.
- `read_cypher` refuses any statement that Relate does not classify as `READ`.
- DELETE and DETACH DELETE are never auto-approved.
- Agent sign-in uses OAuth 2.1 with PKCE and dynamic client registration, confirmed on the phone. Requests expire after 5 minutes, and at most 5 can wait at once.
- An optional read link gives read-only MCP access (`get_schema` and `read_cypher`) to anyone who has the link. Treat it as a secret and rotate it by setting a new `READ_LINK_TOKEN`.
- Relay secrets (`PHONE_TOKEN`, `CLIENT_TOKEN`, `READ_LINK_TOKEN`) are Wrangler secrets and are never committed. The phone stores its relay token with EncryptedSharedPreferences.
- The debug APK is signed with the committed debug keystore `android/app/debug.keystore`, which uses the standard Android debug password. It is for development only.
- The local MCP server, started by **Start MCP**, binds to `0.0.0.0:8765` and has no sign-in. Do not use it on a network you do not trust.

## Tests

```sh
cd android && ./gradlew :mcp:test          # MCP tools, write gate, approval rules
cd android && ./gradlew :app:testDebugUnitTest   # layout checks
cd relay && npm test && npm run typecheck  # relay, including the OAuth flow against wrangler dev
```

## Prior work and AI use

- The project was started on 2026-12-05, during the contest period.
- Third-party code: the upstream Relate engine and Java client (Apache-2.0), JNA, Ktor, Jetpack Compose and AndroidX, and `@cloudflare/workers-oauth-provider`.
- Most of the code was written by Cursor cloud agents under the author's direction. The two agents used in the demo are AI assistants. The demo video uses a synthetic voiceover. Pocket Memory itself calls no LLM and needs no API key.

## Layout

| Path | Role |
|---|---|
| `android/app` | Compose UI: graph, node detail, approvals, rules, relay settings |
| `android/mcp` | MCP JSON-RPC (`POST /mcp`), the `GraphStore` interface and the in-memory stub |
| `android/relate-client` | Upstream Java client, compiled into the app, plus JNA |
| `scripts/build-relate-android.sh` | Pinned Relate checkout, `librelate_ffi.so`, staged Java sources |
| `relay/` | Cloudflare Worker and Durable Object |
| `docs/PLAN.md` | Project plan (Russian) |

## License

Pocket Memory is released under the MIT License, see [LICENSE](LICENSE). The Relate engine and Java client are Apache-2.0, see https://github.com/relatedb/relate.
