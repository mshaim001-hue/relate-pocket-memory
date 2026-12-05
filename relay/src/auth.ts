/**
 * Bearer checks for the two relay secrets.
 * PHONE_TOKEN authenticates the phone. CLIENT_TOKEN authenticates MCP clients.
 * Neither value is written to logs.
 */

export type SecretName = "PHONE_TOKEN" | "CLIENT_TOKEN";

export function bearerToken(header: string | null): string | null {
  if (header == null) return null;
  const match = /^Bearer\s+(\S+)\s*$/i.exec(header);
  return match?.[1] ?? null;
}

/**
 * Compare two secrets without leaking the expected value through an early
 * length check. Both sides are hashed to a fixed length first.
 */
export async function tokensEqual(provided: string, expected: string): Promise<boolean> {
  if (expected.length === 0) return false;
  const encoder = new TextEncoder();
  const [left, right] = await Promise.all([
    crypto.subtle.digest("SHA-256", encoder.encode(provided)),
    crypto.subtle.digest("SHA-256", encoder.encode(expected)),
  ]);
  const a = new Uint8Array(left);
  const b = new Uint8Array(right);
  const subtle = crypto.subtle as SubtleCrypto & {
    timingSafeEqual?: (x: BufferSource, y: BufferSource) => boolean;
  };
  if (typeof subtle.timingSafeEqual === "function") {
    return subtle.timingSafeEqual(a, b);
  }
  const { timingSafeEqual } = await import("node:crypto");
  return timingSafeEqual(a, b);
}

export async function authorized(request: Request, expected: string | undefined): Promise<boolean> {
  if (expected == null || expected.length === 0) return false;
  const provided = bearerToken(request.headers.get("Authorization"));
  if (provided == null) return false;
  return tokensEqual(provided, expected);
}

export function secretForPath(pathname: string): SecretName | null {
  if (pathname === "/mcp") return "CLIENT_TOKEN";
  if (pathname === "/phone" || pathname === "/snapshot") return "PHONE_TOKEN";
  return null;
}
