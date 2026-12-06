import { escapeHtml } from "./status";

/**
 * The browser side of a sign-in. There is no form and no password. The page
 * shows who is asking, waits, and follows the redirect when the phone answers.
 */

export interface WaitPage {
  clientName: string;
  redirectHost: string;
  redirectIsLoopback: boolean;
  requestId: string;
  expiresInMs: number;
}

export function randomNonce(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  return btoa(String.fromCharCode(...bytes));
}

/** Headers for every page here: no framing, no caching, scripts only with this nonce. */
export function pageHeaders(nonce: string): Record<string, string> {
  return {
    "content-type": "text/html; charset=utf-8",
    "cache-control": "no-store",
    "x-content-type-options": "nosniff",
    "x-frame-options": "DENY",
    "referrer-policy": "no-referrer",
    "content-security-policy": [
      "default-src 'none'",
      `script-src 'nonce-${nonce}'`,
      `style-src 'nonce-${nonce}'`,
      "connect-src 'self'",
      "base-uri 'none'",
      "form-action 'none'",
      "frame-ancestors 'none'",
    ].join("; "),
  };
}

const STYLE = `
  :root { color-scheme: light dark; }
  body { margin: 0; font-family: "Iowan Old Style", Palatino, Georgia, serif; background: #f3eee6; color: #1c1915; }
  main { max-width: 34rem; margin: 0 auto; padding: 3rem 1.25rem 4rem; }
  h1 { font-size: 1.6rem; line-height: 1.25; font-weight: 650; margin: 0 0 0.75rem; }
  p { line-height: 1.5; }
  .muted { color: #5c564e; }
  .warn { color: #8a3b12; font-weight: 600; }
  #state { font-weight: 650; }
  @media (prefers-color-scheme: dark) {
    body { background: #1c1915; color: #f3eee6; }
    .muted { color: #b9b2a7; }
    .warn { color: #f0a070; }
  }
`;

/** The script reads its data from `data-` attributes, so no value is ever placed inside JavaScript. */
const SCRIPT = `
(function () {
  var root = document.getElementById("wait");
  var id = root.getAttribute("data-id");
  var deadline = Date.now() + Number(root.getAttribute("data-ms"));
  var state = document.getElementById("state");
  var left = document.getElementById("left");
  var done = false;
  function tick() {
    var s = Math.max(0, Math.ceil((deadline - Date.now()) / 1000));
    left.textContent = Math.floor(s / 60) + ":" + String(s % 60).padStart(2, "0");
  }
  function go(url) { done = true; location.replace(url); }
  function poll() {
    if (done) return;
    fetch("/authorize/wait", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ id: id }),
      cache: "no-store"
    }).then(function (r) { return r.json(); }).then(function (r) {
      if (r.redirectTo) {
        state.textContent = r.status === "approved" ? "Approved. Returning to the agent\\u2026" : "Not approved. Returning to the agent\\u2026";
        go(r.redirectTo);
        return;
      }
      if (r.status === "pending") { setTimeout(poll, 1500); return; }
      done = true;
      state.textContent = r.status === "expired" ? "This request expired." : "This request is no longer valid.";
    }).catch(function () { setTimeout(poll, 3000); });
  }
  setInterval(tick, 1000);
  tick();
  poll();
})();
`;

export function renderWaitPage(page: WaitPage, nonce: string): string {
  const warning = page.redirectIsLoopback
    ? `<p class="warn">The sign-in goes back to an app on your computer. Continue only if you just started it from there.</p>`
    : "";
  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Confirm on your phone</title>
<style nonce="${nonce}">${STYLE}</style>
</head>
<body>
<main id="wait" data-id="${escapeHtml(page.requestId)}" data-ms="${Math.max(0, Math.floor(page.expiresInMs))}">
  <h1>Confirm on your phone</h1>
  <p><strong>${escapeHtml(page.clientName)}</strong> asks to read your Pocket Memory graph and propose changes. Open Pocket Memory on your phone and tap Allow or Reject.</p>
  <p class="muted">The sign-in returns to <strong>${escapeHtml(page.redirectHost)}</strong>. Writes still need your approval on the phone, one by one.</p>
  ${warning}
  <p id="state">Waiting for your answer. Time left: <span id="left"></span></p>
  <noscript><p class="warn">This page needs JavaScript to learn your answer from the phone.</p></noscript>
</main>
<script nonce="${nonce}">${SCRIPT}</script>
</body>
</html>
`;
}

export function renderErrorPage(title: string, detail: string, nonce: string): string {
  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${escapeHtml(title)}</title>
<style nonce="${nonce}">${STYLE}</style>
</head>
<body>
<main>
  <h1>${escapeHtml(title)}</h1>
  <p>${escapeHtml(detail)}</p>
</main>
</body>
</html>
`;
}
