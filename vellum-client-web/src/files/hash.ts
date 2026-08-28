/**
 * Content addressing for attachments — the browser half of the desktop kit's `BlobService.sha256`.
 *
 * The algorithm is not a free choice: the server's blob store addresses content by **lowercase-hex SHA-256**, and a
 * client that computed anything else would upload bytes the server filed under a different name, so a `File` node's
 * `blobHash` would point at nothing. Computing it here rather than asking the server is what makes an attachment
 * work offline — the reference can be recorded, and the file opened again, with no network at all — and it is what
 * makes identical bytes deduplicate on the way up.
 */

/** The Web Crypto surface this needs, narrowed so a test can supply one and Node's `webcrypto` satisfies it. */
export interface SubtleLike {
  digest(algorithm: string, data: BufferSource): Promise<ArrayBuffer>;
}

/** The ambient `crypto.subtle`, or null where it is unavailable (an insecure context, or a stripped runtime). */
function ambientSubtle(): SubtleLike | null {
  const subtle = (globalThis as { crypto?: { subtle?: SubtleLike } }).crypto?.subtle;
  return subtle ?? null;
}

/**
 * The lowercase-hex SHA-256 of `bytes` — the same content address the server's `BlobStore` computes.
 *
 * `crypto.subtle` is only exposed in a **secure context** (https, or localhost). Where it is missing this throws
 * rather than falling back to a JavaScript digest: a silently different hash is the one failure mode that would
 * corrupt a project's references, and it would surface far from its cause.
 */
export async function sha256Hex(bytes: Uint8Array, subtle: SubtleLike | null = ambientSubtle()): Promise<string> {
  if (!subtle) {
    throw new Error(
      "crypto.subtle is unavailable — attachments need a secure context (https or localhost). " +
        "Refusing to hash with anything else: a different digest would address content the server cannot find.",
    );
  }
  const digest = await subtle.digest("SHA-256", bytes as unknown as BufferSource);
  return hex(new Uint8Array(digest));
}

/** Lowercase hex, the encoding Java's `HexFormat.of().formatHex` produces. */
export function hex(bytes: Uint8Array): string {
  let out = "";
  for (const byte of bytes) {
    out += byte.toString(16).padStart(2, "0");
  }
  return out;
}

/** A well-formed blob hash: 64 lowercase hex characters. Used to reject a reference before it reaches the wire. */
export function isBlobHash(value: unknown): value is string {
  return typeof value === "string" && /^[0-9a-f]{64}$/.test(value);
}
