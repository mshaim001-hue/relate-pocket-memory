import { describe, expect, it } from "vitest";
import {
  STATUS_TITLE,
  assembleStatus,
  formatBytes,
  parseSessionFacts,
  renderPublicStatus,
  renderStatusHtml,
  statusFormat,
} from "../src/status";

const secretStatement = "CREATE (:SmokeTest {n:1})";

describe("public status route", () => {
  it("publishes GET / as HTML and GET /status as JSON", () => {
    expect(statusFormat("GET", "/")).toBe("html");
    expect(statusFormat("GET", "/status")).toBe("json");
    expect(statusFormat("POST", "/")).toBeNull();
    expect(statusFormat("PUT", "/status")).toBeNull();
    expect(statusFormat("GET", "/phone")).toBeNull();
    expect(statusFormat("GET", "/mcp")).toBeNull();
    expect(statusFormat("GET", "/snapshot")).toBeNull();
    expect(statusFormat("GET", "/session-status")).toBeNull();
  });
});

describe("session facts", () => {
  it("keeps the public fields and drops graph text and tokens", () => {
    const parsed = parseSessionFacts({
      phoneConnected: true,
      queuedWrites: 2.9,
      snapshot: { bytes: 2048, uploadedAt: "2026-12-05T10:00:00Z", bytesBlob: secretStatement },
      statement: secretStatement,
      token: "phone-token",
      body: secretStatement,
    });
    expect(parsed).toEqual({
      phoneConnected: true,
      queuedWrites: 2,
      snapshot: { bytes: 2048, uploadedAt: "2026-12-05T10:00:00Z" },
    });
    expect(JSON.stringify(parsed)).not.toContain("SmokeTest");
    expect(JSON.stringify(parsed)).not.toContain("phone-token");
  });

  it("accepts a missing snapshot and rejects a bad payload", () => {
    expect(parseSessionFacts({ phoneConnected: false, queuedWrites: 0, snapshot: null })).toEqual({
      phoneConnected: false,
      queuedWrites: 0,
      snapshot: null,
    });
    expect(parseSessionFacts({ phoneConnected: false, queuedWrites: -1, snapshot: null })).toBeNull();
    expect(parseSessionFacts({ phoneConnected: "yes", queuedWrites: 0, snapshot: null })).toBeNull();
    expect(parseSessionFacts(null)).toBeNull();
  });
});

describe("status page", () => {
  it("renders the judge page and the same JSON without secrets", async () => {
    const html = await renderPublicStatus(
      async () => ({
        phoneConnected: true,
        queuedWrites: 1,
        snapshot: { bytes: 1536, uploadedAt: "2026-12-05T10:00:00Z" },
        statement: secretStatement,
      }),
      "html",
      "0.2.0",
      "abc123",
    );
    expect(html.status).toBe(200);
    expect(html.headers.get("content-type")).toContain("text/html");
    expect(html.headers.get("cache-control")).toBe("no-store");
    const page = await html.text();
    expect(page).toContain(`<title>${STATUS_TITLE}</title>`);
    expect(page).toContain("The relay is");
    expect(page).toContain("Connected");
    expect(page).toContain(">1<");
    expect(page).toContain("1.5 KB");
    expect(page).toContain("1536 bytes");
    expect(page).toContain("2026-12-05T10:00:00Z");
    expect(page).toContain("0.2.0");
    expect(page).toContain("abc123");
    expect(page).not.toContain("SmokeTest");
    expect(page).not.toContain("PHONE_TOKEN");
    expect(page).not.toContain("Bearer");

    const json = await renderPublicStatus(
      async () => ({ phoneConnected: false, queuedWrites: 0, snapshot: null }),
      "json",
      "0.2.0",
      "",
    );
    expect(json.headers.get("content-type")).toContain("application/json");
    expect(await json.json()).toEqual({
      ok: true,
      title: STATUS_TITLE,
      phoneConnected: false,
      queuedWrites: 0,
      snapshot: null,
      version: "0.2.0",
      commit: "unstamped",
    });
  });

  it("says the relay is up when the session cannot be read", async () => {
    const response = await renderPublicStatus(
      async () => {
        throw new Error("durable object down " + secretStatement);
      },
      "html",
      "0.2.0",
      "unstamped",
    );
    const page = await response.text();
    expect(page).toContain("The relay is");
    expect(page).toContain("Session status is unavailable");
    expect(page).toContain("Unknown");
    expect(page).not.toContain("SmokeTest");
    expect(page).not.toContain("durable object");
  });

  it("escapes snapshot text in the HTML", () => {
    const status = assembleStatus(
      {
        phoneConnected: false,
        queuedWrites: 0,
        snapshot: { bytes: 12, uploadedAt: "<script>alert(1)</script>" },
      },
      "0.2.0",
      "abc&def",
    );
    const page = renderStatusHtml(status);
    expect(page).toContain("&lt;script&gt;");
    expect(page).not.toContain("<script>alert");
    expect(page).toContain("abc&amp;def");
  });

  it("formats snapshot sizes", () => {
    expect(formatBytes(0)).toBe("0 bytes");
    expect(formatBytes(1536)).toBe("1.5 KB");
    expect(formatBytes(2 * 1024 * 1024)).toBe("2.0 MB");
  });
});
