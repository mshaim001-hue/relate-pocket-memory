import { describe, expect, it } from "vitest";
import {
  SNAPSHOT_FORMAT,
  SNAPSHOT_KEY,
  checkSnapshotRequest,
  readSnapshot,
  writeSnapshot,
  type SnapshotBucket,
  type StoredObject,
} from "../src/snapshot";

class MemoryBucket implements SnapshotBucket {
  object: { bytes: Uint8Array; customMetadata?: Record<string, string> } | null = null;

  async put(
    key: string,
    value: Uint8Array,
    options?: { customMetadata?: Record<string, string> },
  ): Promise<void> {
    expect(key).toBe(SNAPSHOT_KEY);
    this.object = { bytes: value, customMetadata: options?.customMetadata };
  }

  async get(): Promise<StoredObject | null> {
    const current = this.object;
    if (current == null) return null;
    return {
      customMetadata: current.customMetadata,
      arrayBuffer: async () => {
        const copy = new Uint8Array(current.bytes.byteLength);
        copy.set(current.bytes);
        return copy.buffer;
      },
    };
  }
}

describe("snapshot", () => {
  it("stores ciphertext unchanged and has no decrypt step", async () => {
    const cipher = new Uint8Array([1, 2, 3, 9, 9, 4]);
    const bucket = new MemoryBucket();
    const stored = await writeSnapshot(bucket, cipher, SNAPSHOT_FORMAT);
    expect(stored).toMatchObject({ key: SNAPSHOT_KEY, bytes: cipher.byteLength, format: SNAPSHOT_FORMAT });
    const loaded = await readSnapshot(bucket);
    expect(loaded?.bytes).toEqual(cipher);
    expect(loaded?.format).toBe(SNAPSHOT_FORMAT);
    expect("decrypt" in (await import("../src/snapshot"))).toBe(false);
  });

  it("rejects a missing format and an oversized length", () => {
    expect(checkSnapshotRequest(null, 4)).toMatch(/format/);
    expect(checkSnapshotRequest(SNAPSHOT_FORMAT, null)).toMatch(/Content-Length/);
    expect(checkSnapshotRequest(SNAPSHOT_FORMAT, 32 * 1024 * 1024 + 1)).toMatch(/32MB/);
    expect(checkSnapshotRequest(SNAPSHOT_FORMAT, 12)).toBeNull();
  });
});
