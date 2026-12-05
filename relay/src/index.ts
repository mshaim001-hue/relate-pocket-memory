import { authorized, secretForPath } from "./auth";
import { PhoneSession } from "./durable";
import {
  MAX_SNAPSHOT_BYTES,
  SNAPSHOT_FORMAT,
  checkSnapshotRequest,
  readSnapshot,
  writeSnapshot,
  type SnapshotBucket,
  type StoredObject,
} from "./snapshot";

export { PhoneSession };

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    const secretName = secretForPath(url.pathname);
    if (secretName == null || !methodAllowed(request.method, url.pathname)) {
      return new Response("not found", { status: 404 });
    }
    const expected = secretName === "PHONE_TOKEN" ? env.PHONE_TOKEN : env.CLIENT_TOKEN;
    if (!(await authorized(request, expected))) {
      return new Response("unauthorized", { status: 401 });
    }
    if (url.pathname === "/snapshot" && request.method === "PUT") {
      return putSnapshot(request, env.SNAPSHOTS);
    }
    if (url.pathname === "/snapshot" && request.method === "GET") {
      return getSnapshot(env.SNAPSHOTS);
    }
    const stub = env.PHONE_SESSION.get(env.PHONE_SESSION.idFromName("owner"));
    return stub.fetch(request);
  },
};

function methodAllowed(method: string, pathname: string): boolean {
  if (pathname === "/mcp") return method === "POST";
  if (pathname === "/phone") return method === "GET";
  if (pathname === "/snapshot") return method === "PUT" || method === "GET";
  return false;
}

async function putSnapshot(request: Request, bucket: R2Bucket): Promise<Response> {
  const format = request.headers.get("X-Snapshot-Format");
  const declared = request.headers.get("content-length");
  const contentLength = declared == null ? null : Number(declared);
  const problem = checkSnapshotRequest(format, contentLength);
  if (problem != null) return new Response(problem, { status: 400 });
  const bytes = new Uint8Array(await request.arrayBuffer());
  if (bytes.byteLength !== contentLength || bytes.byteLength > MAX_SNAPSHOT_BYTES) {
    return new Response("content-length mismatch", { status: 400 });
  }
  const stored = await writeSnapshot(asBucket(bucket), bytes, format ?? "");
  console.log(JSON.stringify({ event: "snapshot_stored", bytes: stored.bytes, format: stored.format }));
  return Response.json({ stored: true, bytes: stored.bytes, format: stored.format });
}

async function getSnapshot(bucket: R2Bucket): Promise<Response> {
  const stored = await readSnapshot(asBucket(bucket));
  if (stored == null) return new Response("no snapshot", { status: 404 });
  return new Response(bytesToBody(stored.bytes), {
    status: 200,
    headers: {
      "content-type": "application/octet-stream",
      "x-snapshot-format": stored.format || SNAPSHOT_FORMAT,
    },
  });
}

function asBucket(bucket: R2Bucket): SnapshotBucket {
  return {
    put(key, value, options) {
      return bucket.put(key, value, { customMetadata: options?.customMetadata });
    },
    async get(key): Promise<StoredObject | null> {
      const object = await bucket.get(key);
      if (object == null) return null;
      return {
        arrayBuffer: () => object.arrayBuffer(),
        customMetadata: object.customMetadata,
      };
    },
  };
}

function bytesToBody(bytes: Uint8Array): ArrayBuffer {
  const copy = new Uint8Array(bytes.byteLength);
  copy.set(bytes);
  return copy.buffer;
}
