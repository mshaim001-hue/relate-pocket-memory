import { describe, expect, it } from "vitest";
import {
  CHUNK_BYTES,
  MAX_SNAPSHOT_BYTES,
  SNAPSHOT_FORMAT,
  checkSnapshotRequest,
  loadSnapshot,
  planChunks,
  saveSnapshot,
  type ChunkStore,
} from "../src/snapshot";

class MemoryChunks implements ChunkStore {
  private row: { format: string; uploadedAt: string; chunks: Uint8Array[] } | null = null;

  replace(format: string, uploadedAt: string, chunks: Uint8Array[]): void {
    this.row = {
      format,
      uploadedAt,
      chunks: chunks.map((chunk) => new Uint8Array(chunk)),
    };
  }

  load(): { format: string; uploadedAt: string; chunks: Uint8Array[] } | null {
    return this.row;
  }
}

describe("snapshot", () => {
  it("stores ciphertext unchanged across chunks and has no decrypt step", async () => {
    const cipher = new Uint8Array(CHUNK_BYTES + 5);
    cipher[0] = 9;
    cipher[CHUNK_BYTES] = 4;
    cipher[cipher.byteLength - 1] = 7;
    const store = new MemoryChunks();
    const stored = saveSnapshot(store, cipher, SNAPSHOT_FORMAT, "2026-12-05T00:00:00.000Z");
    expect(stored).toEqual({ bytes: cipher.byteLength, format: SNAPSHOT_FORMAT });
    expect(planChunks(cipher)).toHaveLength(2);
    expect(planChunks(cipher)[0]?.byteLength).toBe(CHUNK_BYTES);
    const loaded = loadSnapshot(store);
    expect(loaded?.bytes).toEqual(cipher);
    expect(loaded?.format).toBe(SNAPSHOT_FORMAT);
    expect("decrypt" in (await import("../src/snapshot"))).toBe(false);
  });

  it("replaces the previous snapshot", () => {
    const store = new MemoryChunks();
    saveSnapshot(store, new Uint8Array([1, 2, 3]), SNAPSHOT_FORMAT, "t1");
    saveSnapshot(store, new Uint8Array([9]), SNAPSHOT_FORMAT, "t2");
    expect(loadSnapshot(store)?.bytes).toEqual(new Uint8Array([9]));
  });

  it("rejects a missing format and a body over 20MB", () => {
    expect(checkSnapshotRequest(null, 4)).toMatchObject({ status: 400 });
    expect(checkSnapshotRequest(SNAPSHOT_FORMAT, null)).toMatchObject({ status: 400 });
    expect(checkSnapshotRequest(SNAPSHOT_FORMAT, MAX_SNAPSHOT_BYTES + 1)).toMatchObject({
      status: 413,
      message: "snapshot is larger than 20MB",
    });
    expect(checkSnapshotRequest(SNAPSHOT_FORMAT, MAX_SNAPSHOT_BYTES)).toBeNull();
    expect(() =>
      saveSnapshot(new MemoryChunks(), new Uint8Array(MAX_SNAPSHOT_BYTES + 1), SNAPSHOT_FORMAT, "t"),
    ).toThrow(/20MB/);
  });
});
