/** Text frames on the phone's outbound WebSocket. */
export interface RpcFrame {
  type: "rpc";
  id: string;
  body: string;
}
export interface ResultFrame {
  type: "rpc_result";
  id: string;
  body: string;
}
export function encodeRpc(id: string, body: string): string {
  const frame: RpcFrame = { type: "rpc", id, body };
  return JSON.stringify(frame);
}
export function encodeWelcome(queued: number): string {
  return JSON.stringify({ type: "welcome", queued });
}

/**
 * Sign-in request for the phone. `expiresInMs` is time left, not a timestamp,
 * so a phone with a wrong clock still expires the card on time.
 */
export interface AuthRequestFrame {
  type: "auth_request";
  id: string;
  clientName: string;
  clientDomain: string | null;
  redirectHost: string;
  redirectIsLoopback: boolean;
  expiresInMs: number;
}
export function encodeAuthRequest(frame: Omit<AuthRequestFrame, "type">): string {
  const out: AuthRequestFrame = { type: "auth_request", ...frame };
  return JSON.stringify(out);
}
/** The request is gone (expired or already answered). The phone drops its card. */
export function encodeAuthCancel(id: string): string {
  return JSON.stringify({ type: "auth_cancel", id });
}

export type PhoneMessage =
  | { type: "hello" }
  | ResultFrame
  | { type: "auth_decision"; id: string; allow: boolean }
  | { type: "unknown" };
export function parsePhoneMessage(text: string): PhoneMessage {
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    return { type: "unknown" };
  }
  if (parsed == null || typeof parsed !== "object" || Array.isArray(parsed)) {
    return { type: "unknown" };
  }
  const message = parsed as Record<string, unknown>;
  if (message.type === "hello") return { type: "hello" };
  if (message.type === "rpc_result" && typeof message.id === "string" && typeof message.body === "string") {
    return { type: "rpc_result", id: message.id, body: message.body };
  }
  if (
    message.type === "auth_decision" &&
    typeof message.id === "string" &&
    (message.decision === "allow" || message.decision === "deny")
  ) {
    return { type: "auth_decision", id: message.id, allow: message.decision === "allow" };
  }
  return { type: "unknown" };
}
