import { VellumError } from "../errors.js";
import { abandonIfAborted } from "../progress/safe-points.js";
import type { WorkspaceFacade } from "../runtime/facade.js";
import type { BlobCache } from "./blob-cache.js";
import { MemoryBlobCache } from "./blob-cache.js";
import type { BlobTransport } from "./blob-transport.js";
import {
  attachmentById,
  attachmentsIn,
  createFileOps,
  referencedHashes,
  moveFileOps,
  removeFileOps,
  replaceFileOps,
  type Attachment,
} from "./file-nodes.js";
import { sha256Hex } from "./hash.js";

/**
 * File attachments for the browser — the counterpart to the desktop kit's `BlobService`, and the browser side of
 * the Java tour's scenes 8 (attachments) and 17 (a file conflict).
 *
 * <h2>Why it is shaped like this</h2>
 *
 * The content is content-addressed and lives in the blob store; the project holds only a `blobHash` on a `File`
 * node. Everything below follows from that one split:
 *
 * - **{@link attach} hashes client-side and does not upload.** The reference can be recorded, and the file reopened,
 *   with no network at all — which is the whole point in an offline-first client. Identical bytes deduplicate.
 * - **{@link open} reads the cache, then the server.** A file this device attached is readable offline; one that
 *   arrived in a checkout is fetched once and cached.
 * - **{@link uploadPending} runs before a commit, not on the attach.** Until it succeeds the bytes exist *only* in
 *   the local cache, which is why the cache should be durable ({@link IndexedDbBlobCache}) in a real app.
 * - **{@link remove} drops the reference, never the content.** An older version may still point at it; the server's
 *   GC is what eventually collects an unreferenced blob.
 *
 * <h2>The ordering rule, and why it is the caller's to keep</h2>
 *
 * `uploadPending()` must run **before** the commit that publishes the references — otherwise the commit lands and
 * another client checks out a `File` node whose bytes nobody can serve. {@link commitWithAttachments} does the two
 * in the right order and is what an app should call; the pieces stay public because a caller with its own commit
 * flow (a lock-taking sync, a batched push) needs to sequence them itself.
 */
export class AttachmentService {
  private readonly cache: BlobCache;
  /** Hashes known to be on the server — uploaded from here, or fetched from there. Drives the "pending upload" badge. */
  private readonly onServer = new Set<string>();

  constructor(
    private readonly workspace: WorkspaceFacade,
    private readonly transport: BlobTransport,
    options: { cache?: BlobCache; newId?: () => string } = {},
  ) {
    this.cache = options.cache ?? new MemoryBlobCache();
    this.newId = options.newId ?? (() => crypto.randomUUID());
  }

  private readonly newId: () => string;

  /**
   * Attaches `bytes` as `name` under `folderId`: hashes and caches the content, then records a `File` node that
   * references the hash. **Nothing is uploaded** — {@link uploadPending} does that before the next commit. Returns
   * the new attachment.
   */
  async attach(
    folderId: string | null,
    name: string,
    bytes: Uint8Array,
    contentType = "application/octet-stream",
  ): Promise<Attachment> {
    const blobHash = await sha256Hex(bytes);
    await this.cache.put(blobHash, bytes);
    const id = this.newId();
    await this.workspace.edit(createFileOps(id, folderId, name, blobHash, bytes.byteLength, contentType));
    return { id, name, folderId, blobHash, size: bytes.byteLength, contentType };
  }

  /**
   * The attachment's bytes: the local cache first, then the server (caching what it fetches). Throws
   * {@link BlobUnavailableError} when neither has them — the honest outcome for a reference whose content this
   * device never had and the server cannot serve, e.g. a file another client attached but has not yet pushed.
   */
  async open(attachment: Attachment): Promise<Uint8Array> {
    const cached = await this.cache.get(attachment.blobHash);
    if (cached) return cached;

    const fetched = await this.transport.getBlob(attachment.blobHash);
    if (!fetched) {
      throw new BlobUnavailableError(
        `no content for ${attachment.name} (${attachment.blobHash.slice(0, 12)}…) — it is not cached here and the ` +
          "server does not have it; the client that attached it may not have pushed yet",
        attachment.blobHash,
      );
    }
    await this.cache.put(attachment.blobHash, fetched);
    this.onServer.add(attachment.blobHash); // it came from there, so it is there
    return fetched;
  }

  /** Repoints an attachment at new bytes — a recorded `blobHash` (and `size`) change. The old content is untouched. */
  async replace(attachment: Attachment, bytes: Uint8Array): Promise<Attachment> {
    const blobHash = await sha256Hex(bytes);
    await this.cache.put(blobHash, bytes);
    await this.workspace.edit(replaceFileOps(attachment, blobHash, bytes.byteLength));
    return { ...attachment, blobHash, size: bytes.byteLength };
  }

  /**
   * Moves an attachment into another folder, or to the root with `null`. A no-op when it is already there, so a
   * redundant move does not enter a history as a disagreement two authors can be asked about.
   *
   * <p>The bytes do not move: `blobHash` is untouched, and content addressing means a file's location in the
   * folder tree and its content have never been related.
   */
  async move(attachment: Attachment, newFolderId: string | null): Promise<Attachment> {
    const ops = moveFileOps(attachment, newFolderId);
    if (ops.length === 0) return attachment;
    await this.workspace.edit(ops);
    return { ...attachment, folderId: newFolderId };
  }

  /** Removes the `File` node. The **content lingers** until the server's GC finds it unreferenced by every version. */
  async remove(attachment: Attachment): Promise<void> {
    await this.workspace.edit(removeFileOps(attachment));
  }

  /** The attachments in the working state; pass `folderId` for one folder's files. */
  async list(folderId?: string): Promise<Attachment[]> {
    return attachmentsIn(await this.workspace.project(), folderId);
  }

  /** One attachment by its element id, or null when the working state has no such `File` node. */
  async byId(id: string): Promise<Attachment | null> {
    return attachmentById(await this.workspace.project(), id);
  }

  /**
   * Whether this attachment's bytes are on this device but **not yet known to the server** — the "pending upload"
   * badge. A checked-out file is never mislabelled, because {@link open} records what it fetched as on-server.
   */
  async isPendingUpload(attachment: Attachment): Promise<boolean> {
    if (this.onServer.has(attachment.blobHash)) return false;
    return this.cache.has(attachment.blobHash);
  }

  /** How many referenced attachments are still cache-only. */
  async pendingUploadCount(): Promise<number> {
    return (await this.pendingHashes()).length;
  }

  /**
   * Uploads every referenced blob this device holds and the server does not yet know about, and returns how many
   * went up. Run it **before** the commit that publishes the references. Deduplication means re-attaching an
   * identical file uploads nothing.
   *
   * The server's returned hash is checked against the one the reference was recorded under: if they ever disagree
   * the client and server are addressing content differently, and failing here is far better than committing a
   * reference to bytes filed under another name.
   *
   * Pass `signal` to make it stoppable. It is consulted **between uploads**, never inside one, and stopping
   * rejects with an {@link OperationAbandonedError} — an `AbortError` to anything checking the platform way —
   * whose message says what is still true: the uploads that happened stay on the server and cost nothing twice,
   * the rest stay pending for the next commit, and nothing was committed. See `src/progress/safe-points.ts`.
   */
  async uploadPending(options: { signal?: AbortSignal } = {}): Promise<number> {
    let uploaded = 0;
    for (const hash of await this.pendingHashes()) {
      // The declared safe point, at the top of the loop so stopping is always *between* two uploads and never
      // inside one. Free because blobs are content-addressed and the server deduplicates: an uploaded one stays
      // up and costs nothing twice, and one not yet sent is still referenced by the pending change set.
      //
      // It throws rather than returning short, and that is load-bearing rather than stylistic: a caller that
      // treated a partial upload as an ordinary return and went on to commit would publish references to bytes
      // the server does not have. The hash check below cannot catch that, because the upload it would have
      // checked never ran.
      abandonIfAborted(options.signal, "BETWEEN_ATTACHMENT_UPLOADS");
      const bytes = await this.cache.get(hash);
      if (!bytes) continue; // referenced but not ours to upload — another client attached it
      const stored = await this.transport.putBlob(bytes);
      if (stored !== hash) {
        throw new Error(
          `the server filed this content under ${stored} but the reference was recorded as ${hash} — ` +
            "client and server disagree about content addressing, so the reference would dangle",
        );
      }
      this.onServer.add(hash);
      uploaded += 1;
    }
    return uploaded;
  }

  /**
   * Uploads pending content, then commits — the two in the only order that is safe. A commit that published a
   * reference before its bytes were on the server would be checked out by someone who cannot open the file, and
   * nothing about the project would look wrong.
   */
  async commitWithAttachments(
    message: string,
    policy?: string,
    options: { signal?: AbortSignal } = {},
  ): Promise<{ uploaded: number; outcome: unknown }> {
    const uploaded = await this.uploadPending(options);
    // The last instant at which the safe point's sentence is still true, and the reason it is checked twice.
    // Everything it promises — uploads stay up, the rest stay pending, nothing was committed — holds here and
    // stops holding on the next line, which puts a request on the wire. A caller who aborted while the last blob
    // was in flight would otherwise have their commit go out anyway, and believe it had not: exactly the stop
    // that means neither "stopped" nor "undone" that §4 calls worse than offering none.
    //
    // Past this line the signal reaches nothing, and that is the design rather than an omission. A dispatched
    // commit is the ack-lost case the idempotent commit token exists to survive.
    abandonIfAborted(options.signal, "BETWEEN_ATTACHMENT_UPLOADS");
    const outcome = policy === undefined
      ? await this.workspace.commitWithRebase(message)
      : await this.workspace.commitWithRebase(message, policy);
    return { uploaded, outcome };
  }

  /** The bytes this device is holding for attachments — for a storage report. */
  cacheBytes(): Promise<number> {
    return this.cache.size();
  }

  /**
   * Drops cached content that no `File` node references any more — safe, because anything still referenced is
   * either re-fetchable from the server or, if it is not, still pending upload and must not be dropped. Returns the
   * hashes evicted.
   */
  async evictUnreferenced(): Promise<string[]> {
    const referenced = referencedHashes(await this.workspace.project());
    const evicted: string[] = [];
    for (const hash of await this.cache.hashes()) {
      if (!referenced.has(hash)) {
        await this.cache.delete(hash);
        this.onServer.delete(hash);
        evicted.push(hash);
      }
    }
    return evicted;
  }

  /** Referenced hashes this device holds that the server is not known to have. */
  private async pendingHashes(): Promise<string[]> {
    const referenced = referencedHashes(await this.workspace.project());
    const pending: string[] = [];
    for (const hash of referenced) {
      if (this.onServer.has(hash)) continue;
      if (await this.cache.has(hash)) pending.push(hash);
    }
    return pending;
  }
}

/**
 * A reference whose content this device does not have and the server cannot serve. A distinct type because it is
 * the one attachment failure an app should *expect* and render — most often a file another client attached and has
 * not pushed yet — rather than report as a fault.
 */
export class BlobUnavailableError extends VellumError {
  constructor(
    message: string,
    readonly blobHash: string,
  ) {
    super(message, 0);
  }
}
