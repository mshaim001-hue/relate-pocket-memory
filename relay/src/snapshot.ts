/**
 * Encrypted snapshot storage.
 *
 * The phone encrypts with AES-GCM before upload. The PhoneSession Durable
 * Object stores those bytes in SQLite and returns them unchanged. A SQL value
 * is limited to about 2 MB, so the blob is split into 1 MB chunks. This module
 * has no decrypt function and no key. Format name must match
 * SnapshotCipher.FORMAT in the Android app.
 */

export const SNAPSHOT_KEY = "snapshots/latest.bin";
export const SNAPSHOT_FORMAT = "aes-gcm-v1";
export const CHUNK_BYTES = 1024 * 1024;
export const MAX_SNAPSHOT_BYTES = 20 * 1024 * 1024;

export interface StoredSnapshot {
  bytes: Uint8Array;
  format: string;
  uploadedAt: string;
}

export interface SnapshotCheck {
  status: number;
  message: string;
}

export interface ChunkStore {
  replace(format: string, uploadedAt: string, chunks: Uint8Array[]): void;
  load(): { format: string; uploadedAt: string; chunks: Uint8Array[] } | null;
}

export function checkSnapshotRequest(
  format: string | null,
  contentLength: number | null,
): SnapshotCheck | null {
  if (format !== SNAPSHOT_FORMAT) {
    return { status: 400, message: `format must be ${SNAPSHOT_FORMAT}` };
  }
  if (contentLength == null || !Number.isFinite(contentLength) || contentLength <= 0) {
    return { status: 400, message: "Content-Length is required" };
  }
  if (contentLength > MAX_SNAPSHOT_BYTES) {
    return { status: 413, message: "snapshot is larger than 20MB" };
  }
  return null;
}

/** Copies each slice so a chunk does not share the caller's buffer. */
export function planChunks(bytes: Uint8Array): Uint8Array[] {
  const chunks: Uint8Array[] = [];
  for (let offset = 0; offset < bytes.byteLength; offset += CHUNK_BYTES) {
    const end = Math.min(offset + CHUNK_BYTES, bytes.byteLength);
    const copy = new Uint8Array(end - offset);
    copy.set(bytes.subarray(offset, end));
    chunks.push(copy);
  }
  return chunks;
}

export function joinChunks(chunks: readonly Uint8Array[]): Uint8Array {
  const total = chunks.reduce((sum, chunk) => sum + chunk.byteLength, 0);
  const out = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    out.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return out;
}

export function saveSnapshot(
  store: ChunkStore,
  bytes: Uint8Array,
  format: string,
  uploadedAt: string,
): { bytes: number; format: string } {
  if (bytes.byteLength > MAX_SNAPSHOT_BYTES) {
    throw new Error("snapshot is larger than 20MB");
  }
  store.replace(format, uploadedAt, planChunks(bytes));
  return { bytes: bytes.byteLength, format };
}

export function loadSnapshot(store: ChunkStore): StoredSnapshot | null {
  const row = store.load();
  if (row == null) return null;
  return {
    bytes: joinChunks(row.chunks),
    format: row.format,
    uploadedAt: row.uploadedAt,
  };
}
