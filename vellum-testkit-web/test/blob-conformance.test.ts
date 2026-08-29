import { blobContract } from "../src/contract.js";
import { MemoryBlobStore } from "../src/blobs.js";

/**
 * The in-memory blob store bound to the blob contract. The live counterpart runs in the e2e tier against
 * `transportBlobs` over a real server (`npm run test:blob-contract`), which needs `VELLUM_BLOB_DIR` set — the
 * standalone server routes `/blobs` only when a blob store is wired.
 *
 * A fresh store per check, so deduplication is observed rather than inherited from a previous one.
 */
blobContract("MemoryBlobStore", async () => ({
  blobs: new MemoryBlobStore() as unknown as Record<string, (...args: never[]) => unknown>,
}));
