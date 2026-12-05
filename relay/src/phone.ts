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

export type PhoneMessage =
  | { type: "hello" }
  | ResultFrame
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
  return { type: "unknown" };
}
