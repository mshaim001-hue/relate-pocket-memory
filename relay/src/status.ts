/**
 * Public status for hackathon judges.
 * The page reports whether the relay process is up, whether the phone socket
 * is open, how many propose_write requests are queued, and whether a
 * ciphertext snapshot is stored. It never includes graph rows, queue bodies,
 * or tokens.
 */

export const STATUS_TITLE = "Pocket Memory relay — built on Relate";

export interface SessionFacts {
  phoneConnected: boolean;
  queuedWrites: number;
  snapshot: { bytes: number; uploadedAt: string } | null;
}

export interface RelayStatus {
  ok: true;
  title: typeof STATUS_TITLE;
  phoneConnected: boolean | null;
  queuedWrites: number | null;
  snapshot: { bytes: number; uploadedAt: string } | null;
  version: string;
  commit: string;
}

export function statusFormat(method: string, pathname: string): "html" | "json" | null {
  if (method !== "GET") return null;
  if (pathname === "/") return "html";
  if (pathname === "/status") return "json";
  return null;
}

/** Copies only the public fields. Anything else in the payload is dropped. */
export function parseSessionFacts(value: unknown): SessionFacts | null {
  if (value == null || typeof value !== "object" || Array.isArray(value)) return null;
  const row = value as Record<string, unknown>;
  if (typeof row.phoneConnected !== "boolean") return null;
  if (typeof row.queuedWrites !== "number" || !Number.isFinite(row.queuedWrites) || row.queuedWrites < 0) {
    return null;
  }
  if (row.snapshot == null) {
    return {
      phoneConnected: row.phoneConnected,
      queuedWrites: Math.floor(row.queuedWrites),
      snapshot: null,
    };
  }
  if (typeof row.snapshot !== "object" || Array.isArray(row.snapshot)) return null;
  const snap = row.snapshot as Record<string, unknown>;
  if (typeof snap.bytes !== "number" || !Number.isFinite(snap.bytes) || snap.bytes < 0) return null;
  if (typeof snap.uploadedAt !== "string" || snap.uploadedAt.length === 0 || snap.uploadedAt.length > 64) {
    return null;
  }
  return {
    phoneConnected: row.phoneConnected,
    queuedWrites: Math.floor(row.queuedWrites),
    snapshot: { bytes: Math.floor(snap.bytes), uploadedAt: snap.uploadedAt },
  };
}

export function stamp(value: string | undefined, fallback: string): string {
  const trimmed = (value ?? "").trim().replace(/[\r\n\t]/g, "");
  const clean = trimmed.length === 0 ? fallback : trimmed.slice(0, 64);
  return clean;
}

export function assembleStatus(
  facts: SessionFacts | null,
  version: string,
  commit: string,
): RelayStatus {
  return {
    ok: true,
    title: STATUS_TITLE,
    phoneConnected: facts?.phoneConnected ?? null,
    queuedWrites: facts?.queuedWrites ?? null,
    snapshot: facts?.snapshot ?? null,
    version: stamp(version, "0.2.0"),
    commit: stamp(commit, "unstamped"),
  };
}

export function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} bytes`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

export function renderStatusJson(status: RelayStatus): string {
  return JSON.stringify(status);
}

export function renderStatusHtml(status: RelayStatus): string {
  const phone = status.phoneConnected == null
    ? "Unknown"
    : status.phoneConnected
      ? "Connected"
      : "Not connected";
  const queued = status.queuedWrites == null ? "Unknown" : String(status.queuedWrites);
  const snapshot = status.phoneConnected == null
    ? "Unknown"
    : status.snapshot == null
      ? "None"
      : `${formatBytes(status.snapshot.bytes)} (${status.snapshot.bytes} bytes), updated ${status.snapshot.uploadedAt}`;
  const sessionNote = status.phoneConnected == null
    ? "<p>Session status is unavailable. The worker itself is responding.</p>"
    : "";
  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${escapeHtml(STATUS_TITLE)}</title>
<style>
  :root { color-scheme: light; }
  body { margin: 0; font-family: "Iowan Old Style", Palatino, Georgia, serif; background: #f3eee6; color: #1c1915; }
  main { max-width: 38rem; margin: 0 auto; padding: 3rem 1.25rem 4rem; }
  h1 { font-size: 1.7rem; line-height: 1.25; font-weight: 650; margin: 0 0 0.75rem; }
  p { line-height: 1.5; }
  .lead { color: #4a453e; margin-top: 0; }
  dl { display: grid; grid-template-columns: 9.5rem 1fr; gap: 0.65rem 1rem; margin: 1.5rem 0; }
  dt { color: #5c564e; }
  dd { margin: 0; font-variant-numeric: tabular-nums; }
  .up { color: #1f4e4a; font-weight: 650; }
  footer { margin-top: 2rem; color: #6d675f; font-size: 0.92rem; }
</style>
</head>
<body>
<main>
  <h1>${escapeHtml(STATUS_TITLE)}</h1>
  <p class="lead">The relay is <span class="up">up</span>. It forwards MCP calls to the phone. The stored snapshot is ciphertext only.</p>
  ${sessionNote}
  <dl>
    <dt>Relay</dt><dd class="up">Up</dd>
    <dt>Phone</dt><dd>${escapeHtml(phone)}</dd>
    <dt>Queued writes</dt><dd>${escapeHtml(queued)}</dd>
    <dt>Snapshot</dt><dd>${escapeHtml(snapshot)}</dd>
    <dt>Version</dt><dd>${escapeHtml(status.version)}</dd>
    <dt>Commit</dt><dd>${escapeHtml(status.commit)}</dd>
  </dl>
  <footer>This page shows no graph contents and no tokens. <a href="/status">JSON</a> is the same report.</footer>
</main>
</body>
</html>
`;
}

export async function renderPublicStatus(
  load: () => Promise<unknown>,
  format: "html" | "json",
  version: string,
  commit: string,
): Promise<Response> {
  let facts: SessionFacts | null = null;
  try {
    facts = parseSessionFacts(await load());
  } catch {
    facts = null;
  }
  const status = assembleStatus(facts, version, commit);
  if (format === "json") {
    return new Response(renderStatusJson(status), {
      status: 200,
      headers: {
        "content-type": "application/json; charset=utf-8",
        "cache-control": "no-store",
        "x-content-type-options": "nosniff",
      },
    });
  }
  return new Response(renderStatusHtml(status), {
    status: 200,
    headers: {
      "content-type": "text/html; charset=utf-8",
      "cache-control": "no-store",
      "x-content-type-options": "nosniff",
    },
  });
}

export function escapeHtml(value: string): string {
  return value
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");
}
