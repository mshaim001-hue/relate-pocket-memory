import { describe, expect, it } from "vitest";
import { encodeRpc, encodeWelcome, parsePhoneMessage } from "../src/phone";
import {
  PHONE_OFFLINE,
  classifyRpc,
  decide,
  localResponse,
  offlineReadResult,
  queuedWriteResult,
  rpcId,
} from "../src/protocol";

const readBody = JSON.stringify({
  jsonrpc: "2.0",
  id: 7,
  method: "tools/call",
  params: { name: "read_cypher", arguments: { query: "MATCH (n) RETURN n" } },
});

const schemaBody = JSON.stringify({
  jsonrpc: "2.0",
  id: "s",
  method: "tools/call",
  params: { name: "get_schema", arguments: {} },
});

const writeBody = JSON.stringify({
  jsonrpc: "2.0",
  id: 3,
  method: "tools/call",
  params: { name: "propose_write", arguments: { statement: "CREATE (:Topic {name:'agents'})" } },
});

describe("decide", () => {
  it("forwards reads and writes while the phone is connected", () => {
    expect(decide(true, classifyRpc(readBody))).toBe("forward");
    expect(decide(true, classifyRpc(schemaBody))).toBe("forward");
    expect(decide(true, classifyRpc(writeBody))).toBe("forward");
  });

  it("answers offline reads with phone offline and does not take a snapshot", () => {
    expect(decide(false, classifyRpc(readBody))).toBe("offline-read");
    expect(decide(false, classifyRpc(schemaBody))).toBe("offline-read");
    const result = JSON.parse(offlineReadResult(rpcId(readBody))) as {
      id: number;
      result: { isError: boolean; content: { text: string }[] };
    };
    expect(result.id).toBe(7);
    expect(result.result.isError).toBe(true);
    expect(result.result.content[0]?.text).toBe(PHONE_OFFLINE);
    expect(offlineReadResult.length).toBe(1);
  });

  it("queues propose_write while the phone is offline and does not apply it", () => {
    expect(decide(false, classifyRpc(writeBody))).toBe("queue-write");
    const result = JSON.parse(queuedWriteResult(3, "q-1")) as {
      result: { isError: boolean; content: { text: string }[] };
    };
    expect(result.result.isError).toBe(false);
    expect(JSON.parse(result.result.content[0]?.text ?? "{}")).toEqual({
      queued: true,
      queueId: "q-1",
      applied: false,
    });
  });

  it("answers initialize locally when the phone is offline", () => {
    const body = JSON.stringify({ jsonrpc: "2.0", id: 1, method: "initialize" });
    expect(decide(false, classifyRpc(body))).toBe("local");
    const result = JSON.parse(localResponse(body) ?? "{}") as {
      result: { serverInfo: { name: string }; protocolVersion: string };
    };
    expect(result.result.protocolVersion).toBe("2025-03-26");
    expect(result.result.serverInfo.name).toBe("pocket-memory-relay");
    const listed = JSON.parse(
      localResponse(JSON.stringify({ jsonrpc: "2.0", id: 2, method: "tools/list" })) ?? "{}",
    ) as { result: { tools: { name: string }[] } };
    expect(listed.result.tools.map((tool) => tool.name)).toEqual([
      "get_schema",
      "read_cypher",
      "propose_write",
    ]);
  });

  it("treats a missing id as a notification", () => {
    const body = JSON.stringify({ jsonrpc: "2.0", method: "notifications/initialized" });
    expect(classifyRpc(body).kind).toBe("notification");
    expect(decide(false, classifyRpc(body))).toBe("accept-notification");
    expect(decide(true, classifyRpc(body))).toBe("forward");
  });

  it("rejects a body that is not a JSON object", () => {
    const kind = classifyRpc("[]");
    expect(kind.kind).toBe("invalid");
    expect(decide(true, kind)).toBe("invalid");
  });
});

describe("phone frames", () => {
  it("round-trips an rpc frame and a result", () => {
    const encoded = encodeRpc("abc", readBody);
    expect(JSON.parse(encoded)).toEqual({ type: "rpc", id: "abc", body: readBody });
    expect(parsePhoneMessage(JSON.stringify({ type: "rpc_result", id: "abc", body: "{}" }))).toEqual({
      type: "rpc_result",
      id: "abc",
      body: "{}",
    });
    expect(parsePhoneMessage('{"type":"hello"}')).toEqual({ type: "hello" });
    expect(JSON.parse(encodeWelcome(2))).toEqual({ type: "welcome", queued: 2 });
  });
});
