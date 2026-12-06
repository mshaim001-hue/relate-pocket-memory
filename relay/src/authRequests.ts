/**
 * Sign-in requests waiting for the owner's answer on the phone.
 *
 * `/authorize` does not show a login form. It stores one of these, sends it to
 * the phone, and shows the browser a page that polls until the phone answers.
 * The id is 32 random bytes. It is the only thing the browser page holds, so it
 * is never logged and never put in a URL.
 */

/** Five minutes without an answer and the request expires. */
export const AUTH_REQUEST_TTL_MS = 5 * 60 * 1000;
/** Stops a stranger who registered a client from filling the phone with cards. */
export const MAX_PENDING_AUTH_REQUESTS = 5;
/** Answered or expired rows stay this long, then they are deleted. */
export const AUTH_REQUEST_KEEP_MS = 60 * 60 * 1000;

export type AuthStatus = "pending" | "approved" | "denied" | "expired" | "consumed";

export interface AuthRow {
  status: AuthStatus;
  expiresAt: number;
}

export function isAuthStatus(value: unknown): value is AuthStatus {
  return (
    value === "pending" ||
    value === "approved" ||
    value === "denied" ||
    value === "expired" ||
    value === "consumed"
  );
}

/** A pending row past its deadline is expired even if nothing has updated it yet. */
export function effectiveStatus(row: AuthRow, now: number): AuthStatus {
  if (row.status === "pending" && row.expiresAt <= now) return "expired";
  return row.status;
}

/**
 * `AUTH_REQUEST_TTL_SECONDS` exists so tests do not wait five minutes. An
 * unset or invalid value means five minutes.
 */
export function authRequestTtlMs(raw: string | undefined): number {
  if (raw == null) return AUTH_REQUEST_TTL_MS;
  const seconds = Number(raw);
  if (!Number.isFinite(seconds) || seconds <= 0 || seconds > 600) return AUTH_REQUEST_TTL_MS;
  return Math.round(seconds * 1000);
}

export function newRequestId(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(32));
  return Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
}

export function isRequestId(value: unknown): value is string {
  return typeof value === "string" && /^[0-9a-f]{64}$/.test(value);
}
