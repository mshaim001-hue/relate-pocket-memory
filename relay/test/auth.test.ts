import { describe, expect, it } from "vitest";
import { authorized, bearerToken, secretForPath, tokensEqual } from "../src/auth";

describe("auth", () => {
  it("assigns the phone secret and the client secret to different paths", () => {
    expect(secretForPath("/phone")).toBe("PHONE_TOKEN");
    expect(secretForPath("/snapshot")).toBe("PHONE_TOKEN");
    expect(secretForPath("/mcp")).toBe("CLIENT_TOKEN");
    expect(secretForPath("/")).toBeNull();
    expect(secretForPath("/status")).toBeNull();
    expect(secretForPath("/other")).toBeNull();
  });

  it("parses a bearer token and ignores other schemes", () => {
    expect(bearerToken("Bearer phone-secret")).toBe("phone-secret");
    expect(bearerToken("bearer client-secret")).toBe("client-secret");
    expect(bearerToken("Basic dXNlcjpwYXNz")).toBeNull();
    expect(bearerToken(null)).toBeNull();
  });

  it("accepts only the matching secret", async () => {
    expect(await tokensEqual("same-token", "same-token")).toBe(true);
    expect(await tokensEqual("same-token", "other-token")).toBe(false);
    expect(await tokensEqual("same-token", "")).toBe(false);
    const request = new Request("https://relay.example/mcp", {
      headers: { Authorization: "Bearer client-secret" },
    });
    expect(await authorized(request, "client-secret")).toBe(true);
    expect(await authorized(request, "phone-secret")).toBe(false);
    expect(await authorized(request, undefined)).toBe(false);
  });
});
