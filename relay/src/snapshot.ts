/**
 * Encrypted snapshot storage.
 *
 * The phone encrypts with AES-GCM before upload. This process stores and
 * returns the bytes unchanged. It has no decrypt function and no key binding.
 * Format name must match SnapshotCipher.FORMAT in the Android app.
 */

export const SNAPSHOT_KEY = "snapshots/latest.bin";
export const SNAPSHOT_FORMAT = "aes-gcm-v1";
export const MAX_SNAPSHOT_BYTES = 32 * 1024 * 1024;

export interface StoredSnapshot {
  bytes: Uint8Array;
  format: string;
  uploadedAt: string;
}

export interface SnapshotBucket {
  put(
    key: string,
    value: Uint8Array,
    options?: { customMetadata?: Record<string, string> },
  ): Promise<unknown>;
  get(key: string): Promise<StoredObject | null>;
}

export interface StoredObject {
  arrayBuffer(): Promise<ArrayBuffer>;
  customMetadata?: Record<string, string>;
}

export function checkSnapshotRequest(
  format: string | null,
  contentLength: number | null,
): string | null {
  if (format !== SNAPSHOT_FORMAT) return `format must be ${SNAPSHOT_FORMAT}`;
  if (contentLength == null || !Number.isFinite(contentLength) || contentLength <= 0) {
    return "Content-Length is required";
  }
  if (contentLength > MAX_SNAPSHOT_BYTES) return "snapshot is larger than 32MB";
  return null;
}

export async function writeSnapshot(
  bucket: SnapshotBucket,
  bytes: Uint8Array,
  format: string,
): Promise<{ key: string; bytes: number; format: string }> {
  const uploadedAt = new Date().toISOString();
  await bucket.put(SNAPSHOT_KEY, bytes, {
    customMetadata: { format, uploadedAt },
  });
  return { key: SNAPSHOT_KEY, bytes: bytes.byteLength, format };
}

export async function readSnapshot(bucket: SnapshotBucket): Promise<StoredSnapshot | null> {
  const object = await bucket.get(SNAPSHOT_KEY);
  if (object == null) return null;
  const bytes = new Uint8Array(await object.arrayBuffer());
  return {
    bytes,
    format: object.customMetadata?.format ?? "",
    uploadedAt: object.customMetadata?.uploadedAt ?? "",
  };
}
