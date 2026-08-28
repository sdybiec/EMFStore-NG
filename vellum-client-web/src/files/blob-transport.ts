import type { VellumTransport } from "../transport.js";

/**
 * The blob-bytes transport seam — the browser's counterpart to the desktop kit's `BlobTransport`, over spec §14.6's
 * two endpoints: `POST /blobs` (octet-stream body, deduplicated server-side, answers `{ ref }`) and
 * `GET /blobs/{hash}`.
 *
 * It is a seam rather than a direct call for the same reason the desktop's is: it keeps
 * {@link AttachmentService} testable without a server, and it is the one place a host with a different blob
 * backend (a CDN, a signed-URL scheme) would substitute.
 */
export interface BlobTransport {
  /**
   * Uploads `bytes` and returns the server's content-addressed hash. Because the store is content-addressed the
   * returned hash equals the client's own SHA-256 of the same bytes — {@link AttachmentService} verifies that, so a
   * hashing divergence surfaces at the upload rather than as a dangling reference later.
   */
  putBlob(bytes: Uint8Array): Promise<string>;
  /** Downloads a blob's bytes by hash, or null when the server has no such blob. */
  getBlob(hash: string): Promise<Uint8Array | null>;
}

/** The reply `POST /blobs` sends. */
interface BlobRefReply {
  ref?: string;
}

/**
 * The production {@link BlobTransport} over a {@link VellumTransport} — session, correlation id and typed-error
 * mapping come along for free, which is why it takes the transport rather than a bare `fetch`.
 */
export function transportBlobs(transport: VellumTransport): BlobTransport {
  return {
    async putBlob(bytes: Uint8Array): Promise<string> {
      const reply = await transport.requestBytes<BlobRefReply>("POST", "/blobs", { body: bytes });
      const ref = reply?.ref;
      if (typeof ref !== "string" || ref === "") {
        throw new Error("POST /blobs answered without a content-addressed ref");
      }
      return ref;
    },
    getBlob(hash: string): Promise<Uint8Array | null> {
      return transport.fetchBytes(`/blobs/${encodeURIComponent(hash)}`);
    },
  };
}
