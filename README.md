# Pocket Memory — built on Relate

Pocket Memory is an Android app that keeps a personal knowledge graph on the phone. Relationships are the model, not a side store: platforms, channels, posts, and the links between them are nodes and edges in [Relate](https://github.com/relatedb/relate). You can browse that graph, search it, edit it by hand, and let an MCP agent read it. An agent cannot change it until you approve the write on the phone.

This repository is the phase-1 scaffold for the Relate hackathon. The screens and the write gate run on an in-memory graph when the native library is not loaded. When `librelate_ffi.so` is packaged, the same screens talk to Relate through its Java client.

## How it uses Relate

Relate runs embedded, in **single-file** mode (`pocket.rl` in the app's private files directory).

One file is the whole store: copy it and you have moved the memory to another assistant, and a backup is that same file. A judge can open a copy with the Relate CLI without a phone. The app does not treat Relate as a blob of JSON behind a repository interface. Labels and relationships are the questions the product asks (which platform a post was published on, which account is closed, which write an agent proposed).

The Java client is `ai.relatedb:relate` from `clients/java` at commit `787c69e99e4f323b7abe79de79ccd066aa63cd54` (the 1.5.1 client sources; Android FFI is the upstream `scripts/build-android.sh` from that commit, ADR-0750). There is no published Android AAR, so this repo builds `librelate_ffi.so` for `arm64-v8a` with cargo-ndk and NDK r28, which links 16 KB ELF alignment by default. The build checks that every `PT_LOAD` segment is 16 KB aligned, strips the library, and copies it to `jniLibs`. The `.so` is not committed.

On Android the client loads the library by name through JNA's Android archive (`net.java.dev.jna:jna` AAR). `android.jar` has no `java.util.HexFormat`, so the build script replaces that one helper in the staged `NativeLoader` with the same lowercase hex. The staged sources are gitignored.

Reads and writes are split with `Connection.classify`. `read_cypher` runs only a statement classified as `READ`. Anything else becomes a proposal. On the Relate backend, Allow, Always allow similar, and a matching rule are the paths that execute it, each inside a transaction (`begin` / `commit`, `rollback` on failure). The in-memory stub records the decision and does not execute Cypher. A remembered rule is a `(:Rule)` node linked to the `(:Change)` that created it. The shape ignores literal values. DELETE and DETACH DELETE cannot be remembered.

## What is verified and what is stubbed

Verified in unit tests, without a device:

- `get_schema`, `read_cypher`, and `propose_write` answer JSON-RPC `tools/call`.
- A write sent to `read_cypher` is refused and does not add nodes.
- `propose_write` stores a pending proposal and does not add nodes.
- Approving that proposal on the in-memory store still does not execute the statement.
- `POST /mcp` on the local Ktor server returns a schema response.

Not verified here:

- Loading `librelate_ffi.so` on an emulator or a phone, and running Cypher against `pocket.rl`.
- The judge command. `make demo` prints a placeholder and exits. It does not start Relate or a web viewer yet.
- The change-journal nodes `(:Change)` and LAN discovery.
- The Android side of agent sign-in (the `auth_request` card, notification and Connected agents screen). The frame parsing and the waiting list are unit tested in `:mcp`. The Compose screens and the service compile and the existing layout tests pass, but they have not run on a device or emulator, and the new cards have no layout test.
- Sign-in with Claude, Codex or MCP Inspector against a deployed relay. The relay's own tests drive the full flow against `wrangler dev` (see `relay/README.md`).
- A phone or emulator actually dialing the relay. The Worker and the Android client are implemented. Offline `get_schema` and `read_cypher` return `phone offline` because the snapshot in the Durable Object is AES-GCM ciphertext and the Worker has no key. See `relay/README.md`.

The debug APK workflow builds the native library and uploads the APK. That checks the compile and the 16 KB alignment. It does not boot Android.

The phone has a Settings screen for the relay URL and the phone token. The token is stored with EncryptedSharedPreferences and is not logged. Connect opens a foreground service so the socket can stay up with the screen off. Queued `propose_write` calls show up on Approvals with Allow, Always allow, and Reject. Always allow stores a `(:Rule)` linked to the `(:Change)` that created it. A later write from the same agent with the same shape (operations, labels, relationship types; not the literal values) is applied and logged as `auto-approved`. DELETE and DETACH DELETE are never auto-approved. The Rules screen lists rules, the auto-approve count, and a one-tap revoke. The first launch seeds a demo graph when the store is empty.

`GET /` on the relay is a public status page for judges. See `relay/README.md`.

## Connect any agent: give it the address

An agent that speaks MCP over HTTP needs one thing from you: the relay address with `/mcp` on the end, for example `https://pocket-memory-relay.<your-subdomain>.workers.dev/mcp`. There is no token to copy and no file to edit. The agent signs in by the MCP authorization standard (OAuth 2.1 with PKCE, dynamic client registration), and you confirm on the phone.

You still add that address once to the agent's own list of connectors. That step is the agent's, not ours:

- **Claude:** Settings, Connectors, **Add custom connector**, paste the address.
- **Codex:** run `codex mcp add pocket-memory --url https://<relay-host>/mcp` in your terminal.
- **MCP Inspector:** `npx @modelcontextprotocol/inspector`, transport Streamable HTTP, the same address, then **Open Auth Settings** and run the guided flow.

What happens next:

1. The agent opens a browser page that says **Confirm on your phone**. It has no password field.
2. The phone shows a notification and a card on Approvals: "*name* asks for access". **Allow** or **Reject**. With no answer in 5 minutes the request expires.
3. On Allow the browser returns to the agent, which now holds a token (1 hour, renewed by a 30-day refresh token).

The token reads the graph and proposes changes. It cannot write: `propose_write` still waits for your Allow on Approvals, one write at a time. Settings, **Connected agents** lists each agent with the time it last called, and **Disconnect** ends that agent's access without touching the others.

Kiro keeps using the long `CLIENT_TOKEN` as a bearer token. It has not been checked against OAuth for remote servers. `relay/README.md` has the deploy steps and the endpoint list.

## Share read access with a link

Anyone who has the read link can read the whole graph through MCP, with no sign-in and no confirmation on the phone. It is meant for a post like "connect your agent and it will always know the active hackathons and results". Give people this JSON:

```json
{
  "mcpServers": {
    "pocket-memory": {
      "type": "http",
      "url": "https://mcp.underdot.net/r/<READ_LINK_TOKEN>/mcp"
    }
  }
}
```

The link offers `get_schema` and `read_cypher` only. `propose_write` is refused, and `read_cypher` runs only statements the phone classifies as READ. Reads need the phone online. Use the `mcp.underdot.net` address in posts: on `*.workers.dev` Cloudflare refuses some HTTP clients (`Python-urllib`) with error 1010. To turn every old link off, set a new secret: `openssl rand -hex 16 | npx wrangler secret put READ_LINK_TOKEN`.

## Build

Requirements: JDK 21, Android SDK 35, Android NDK `28.2.13676358`, rustup (the script installs Rust 1.99.1 and cargo-ndk 4.1.2). The phone or emulator ABI is `arm64-v8a`. `minSdk` is 26.

```sh
export ANDROID_HOME="$HOME/android-sdk"   # or the SDK you already have
bash scripts/build-relate-android.sh      # clones Relate, builds the .so, stages Java
cd android && ./gradlew :mcp:test assembleDebug
```

`SKIP_NATIVE=1 bash scripts/build-relate-android.sh` only stages the Java client, which is enough to compile the app. Without the `.so`, the process logs that Relate did not open and uses the in-memory graph.

The debug APK is `android/app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions (`.github/workflows/debug-apk.yml`) runs the same native build and uploads that APK as `pocket-memory-debug-apk`.

Every debug build is signed with the committed keystore `android/app/debug.keystore` (alias `androiddebugkey`, store and key password `android`). CI sets `versionCode` from `GITHUB_RUN_NUMBER`, so a later APK installs over the previous one and keeps the on-phone graph. The signing certificate SHA-256 is `B8:C2:BD:4E:C6:6C:41:D7:D6:05:74:93:32:63:3C:DF:BC:9D:41:96:D9:AA:D6:96:94:AB:FF:FB:78:A5:66:C1`.

Once a relay URL and phone token are saved, the app connects on launch, after reboot, and after an update, and it uploads a fresh encrypted snapshot after it connects and after each graph change.

```sh
make demo
```

## Layout

| Path | Role |
|---|---|
| `android/app` | Compose UI: graph, node detail, approvals, rules, and relay settings. Search sits on the graph. Add and edit are a button. Query is in the graph menu. |
| `android/mcp` | MCP JSON-RPC (`POST /mcp`) and the `GraphStore` interface, including the in-memory stub |
| `android/relate-client` | Upstream Java client, compiled into the app, plus JNA |
| `scripts/build-relate-android.sh` | Pinned Relate checkout, `librelate_ffi.so`, Java sources |
| `docs/PLAN.md` | Project plan |
| `relay/` | Cloudflare Worker and Durable Object. The phone dials out; MCP clients use `POST /mcp`. Deploy steps are in `relay/README.md` |

The MCP server binds to `0.0.0.0:8765` only after you tap **Start MCP**. That local server has no sign-in. Do not expose that port on a network you do not trust. The approval screen is the write gate.

## License of upstream code

The Relate engine and Java client are Apache-2.0, from https://github.com/relatedb/relate at the commit named above. This scaffold does not ship their logo or imply that Neo4j approves the app.
