import { describe, expect, it } from "vitest";
import { AttachmentService, BlobUnavailableError } from "../src/files/attachments.js";
import { OperationAbandonedError } from "../src/progress/safe-points.js";
import { MemoryBlobCache } from "../src/files/blob-cache.js";
import type { BlobTransport } from "../src/files/blob-transport.js";
import { transportBlobs } from "../src/files/blob-transport.js";
import { attachmentsIn, moveFileOps, referencedHashes, FILE_TYPE, BLOB_HASH, SIZE } from "../src/files/file-nodes.js";
import { hex, isBlobHash, sha256Hex } from "../src/files/hash.js";
import { VellumTransport } from "../src/transport.js";
import { loopback } from "../src/runtime/protocol.js";
import { serveEngine } from "../src/runtime/host.js";
import { WorkspaceClient } from "../src/runtime/client.js";
import { workspaceFacade, type WorkspaceFacade } from "../src/runtime/facade.js";
import { WorkspaceHost, createWorkspaceHostEngine, type SyncEndpoint } from "../src/runtime/workspace-host.js";
import { MemoryPendingLogStore } from "../src/pending/store.js";
import { MemoryWorkspaceStore } from "../src/workspace/store.js";
import { FileAwareBundle } from "./fake-engine.js";
import { mockFetch } from "./support.js";

/**
 * File attachments in the browser (spec §14.6; the Java tour's scenes 8 and 17).
 *
 * The property under test throughout is the one the whole design exists for: **the reference and the content move
 * separately, and the client must never publish one without the other.** Attaching works with no network; opening
 * works from the cache; and the upload happens before the commit, not with it.
 */

/** A blob store that behaves like the server's: content-addressed, deduplicating, 404 for the absent. */
class FakeBlobs implements BlobTransport {
  readonly stored = new Map<string, Uint8Array>();
  uploads = 0;

  async putBlob(bytes: Uint8Array): Promise<string> {
    this.uploads += 1;
    const hash = await sha256Hex(bytes);
    this.stored.set(hash, new Uint8Array(bytes));
    return hash;
  }

  async getBlob(hash: string): Promise<Uint8Array | null> {
    const found = this.stored.get(hash);
    return found ? new Uint8Array(found) : null;
  }
}

/** The minimal endpoint the host needs; nothing here exercises the sync path. */
class QuietServer implements SyncEndpoint {

  /**
   * No snapshot here, so no digest — the honest answer for a fake that stores no versioned history.
   *
   * `null` is a real answer rather than a shrug: option B stores a digest only where a snapshot lands, so most
   * versions legitimately have none, and `verifyAgainstServer` reports that as `unverified` rather than folding
   * it into `agreed`. Required by `SyncEndpoint` rather than optional, which is how the compiler brought every
   * fake in this package here by name the moment the method was added.
   */
  async stateDigest(): Promise<string | null> {
    return null;
  }
  head = "v0";
  async headOf(): Promise<string> {
    return this.head;
  }
  async getChanges(): Promise<unknown> {
    return [];
  }
  async checkout(): Promise<{ project: unknown; version: string }> {
    return { project: { elements: [] }, version: this.head };
  }
  async checkoutVersion(_p: string, version: string): Promise<{ project: unknown; version: string }> {
    return { project: { elements: [] }, version };
  }
  async share(): Promise<{ version: string }> {
    return { version: "v1" };
  }
  async commit(): Promise<{ version: string; branch: string; sequence: number }> {
    this.head = `v${Number(this.head.slice(1)) + 1}`;
    return { version: this.head, branch: "main", sequence: 1 };
  }
}

async function openWorkspace(): Promise<WorkspaceFacade> {
  const host = new WorkspaceHost({
    bundle: new FileAwareBundle(),
    store: new MemoryWorkspaceStore(),
    pendingLog: new MemoryPendingLogStore(),
    endpoint: new QuietServer(),
    projectId: "proj",
  });
  const [app, engine] = loopback();
  serveEngine(engine, createWorkspaceHostEngine(host));
  const facade = workspaceFacade(new WorkspaceClient(app));
  await facade.open({ elements: [] }, "v0");
  return facade;
}

const bytes = (text: string) => new TextEncoder().encode(text);

/**
 * A facade that counts commits, wrapped rather than spread.
 *
 * Spreading it loses every method: the facade's are on a prototype, so `{...ws, commitWithRebase}` yields an
 * object whose `edit` is undefined and whose failure looks nothing like the thing under test. A proxy forwards
 * the rest untouched.
 */
function countingCommits(ws: WorkspaceFacade, counter: { n: number }): WorkspaceFacade {
  return new Proxy(ws, {
    get(target, prop, receiver) {
      if (prop === "commitWithRebase") {
        return (...args: unknown[]) => {
          counter.n += 1;
          return (Reflect.get(target, prop, receiver) as (...a: unknown[]) => unknown).apply(target, args);
        };
      }
      return Reflect.get(target, prop, target);
    },
  }) as WorkspaceFacade;
}

describe("content addressing", () => {
  it("computes the lowercase-hex SHA-256 the server files content under", async () => {
    // The empty string's SHA-256 — a fixed, independently checkable value. If this ever changes, every reference
    // this client has ever written points at content the server cannot find.
    expect(await sha256Hex(new Uint8Array(0))).toBe(
      "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
    );
    expect(isBlobHash(await sha256Hex(bytes("hello")))).toBe(true);
  });

  it("refuses to hash rather than substitute a different digest", async () => {
    await expect(sha256Hex(bytes("x"), null)).rejects.toThrow(/secure context/);
  });

  it("hex-encodes exactly as Java's HexFormat does — lowercase, zero-padded", () => {
    expect(hex(new Uint8Array([0, 1, 15, 16, 255]))).toBe("00010f10ff");
  });
});

describe("AttachmentService", () => {
  it("attaches with no network at all, and the bytes are readable immediately", async () => {
    const blobs = new FakeBlobs();
    const files = new AttachmentService(await openWorkspace(), blobs, { cache: new MemoryBlobCache() });

    const attached = await files.attach(null, "notes.txt", bytes("written on a train"), "text/plain");

    expect(blobs.uploads).toBe(0); // nothing went to the server
    expect(attached.blobHash).toBe(await sha256Hex(bytes("written on a train")));
    expect(attached.size).toBe(18);
    expect(new TextDecoder().decode(await files.open(attached))).toBe("written on a train");
    expect(await files.isPendingUpload(attached)).toBe(true);
  });

  it("records a File node the desktop would recognise", async () => {
    const ws = await openWorkspace();
    const files = new AttachmentService(ws, new FakeBlobs(), { cache: new MemoryBlobCache() });

    const attached = await files.attach("folder-1", "spec.pdf", bytes("%PDF"), "application/pdf");

    const project = (await ws.project()) as { elements: Array<Record<string, unknown>> };
    const node = project.elements.find((e) => e.id === attached.id)!;
    expect(node.type).toBe(FILE_TYPE);
    const attributes = node.attributes as Record<string, { k: string; v: unknown }>;
    expect(attributes[BLOB_HASH]).toEqual({ k: "s", v: attached.blobHash });
    expect(attributes[SIZE]).toEqual({ k: "l", v: "4" }); // `l` as a decimal string, because size is a Java long
    expect((node.references as Record<string, string[]>).container).toEqual(["folder-1"]);
  });

  it("uploads only what the server lacks, and only when asked", async () => {
    const blobs = new FakeBlobs();
    const files = new AttachmentService(await openWorkspace(), blobs, { cache: new MemoryBlobCache() });
    const a = await files.attach(null, "a.txt", bytes("alpha"));
    await files.attach(null, "duplicate.txt", bytes("alpha")); // identical content, different name

    expect(await files.pendingUploadCount()).toBe(1); // one hash, not two — dedup is by content

    expect(await files.uploadPending()).toBe(1);
    expect(blobs.uploads).toBe(1);
    expect(await files.isPendingUpload(a)).toBe(false);

    expect(await files.uploadPending()).toBe(0); // idempotent: the server already has it
    expect(blobs.uploads).toBe(1);
  });

  it("stops between uploads, leaving the sent ones up and the rest pending", async () => {
    // The safe point's own sentence, asserted rather than trusted. Both halves matter: what went up stays up
    // (content-addressed, so it costs nothing twice) and what did not is still pending for the next commit.
    const blobs = new FakeBlobs();
    const stop = new AbortController();
    const stopping: BlobTransport = {
      putBlob: async (b) => {
        const hash = await blobs.putBlob(b);
        stop.abort(); // pressed while the first upload was in flight
        return hash;
      },
      getBlob: (h) => blobs.getBlob(h),
    };
    const files = new AttachmentService(await openWorkspace(), stopping, { cache: new MemoryBlobCache() });
    await files.attach(null, "a.txt", bytes("alpha"));
    await files.attach(null, "b.txt", bytes("beta"));
    await files.attach(null, "c.txt", bytes("gamma"));
    expect(await files.pendingUploadCount()).toBe(3);

    const abandoned = await files.uploadPending({ signal: stop.signal }).catch((e: unknown) => e);

    expect(abandoned).toBeInstanceOf(OperationAbandonedError);
    expect((abandoned as OperationAbandonedError).safePoint).toBe("BETWEEN_ATTACHMENT_UPLOADS");
    expect((abandoned as Error).name).toBe("AbortError"); // platform code branches on the name, not the type
    expect((abandoned as Error).message).toContain("the rest stay pending");
    expect(blobs.uploads).toBe(1); // the upload in flight finished; the next one never began
    expect(await files.pendingUploadCount()).toBe(2);

    // And the claim in full: a later call sends what was left, not everything again.
    expect(await files.uploadPending()).toBe(2);
    expect(blobs.uploads).toBe(3);
    expect(await files.pendingUploadCount()).toBe(0);
  });

  it("does not commit after a stopped upload", async () => {
    // The reason stopping throws instead of returning short. A caller that treated a partial upload as an
    // ordinary return would publish references to bytes the server does not have — and nothing would look wrong
    // until somebody opened the file.
    const blobs = new FakeBlobs();
    const stop = new AbortController();
    const stopping: BlobTransport = {
      putBlob: async (b) => {
        const hash = await blobs.putBlob(b);
        stop.abort();
        return hash;
      },
      getBlob: (h) => blobs.getBlob(h),
    };
    const commits = { n: 0 };
    const files = new AttachmentService(
      countingCommits(await openWorkspace(), commits),
      stopping,
      { cache: new MemoryBlobCache() },
    );
    await files.attach(null, "a.txt", bytes("alpha"));
    await files.attach(null, "b.txt", bytes("beta"));

    await expect(files.commitWithAttachments("adds two files", undefined, { signal: stop.signal }))
      .rejects.toThrow(/nothing was committed/);

    expect(commits.n).toBe(0);
  });

  it("stops before dispatching the commit when the abort lands on the last upload", async () => {
    // The one-blob case, which is the whole reason the safe point is consulted twice. The loop finishes its only
    // upload and exits normally, so a check that lived only inside it would have seen nothing — and the commit
    // would have gone out after a stop the user believed had worked.
    const blobs = new FakeBlobs();
    const stop = new AbortController();
    const stopping: BlobTransport = {
      putBlob: async (b) => {
        const hash = await blobs.putBlob(b);
        stop.abort();
        return hash;
      },
      getBlob: (h) => blobs.getBlob(h),
    };
    const commits = { n: 0 };
    const files = new AttachmentService(
      countingCommits(await openWorkspace(), commits),
      stopping,
      { cache: new MemoryBlobCache() },
    );
    await files.attach(null, "only.txt", bytes("alpha"));

    await expect(files.commitWithAttachments("adds one file", undefined, { signal: stop.signal }))
      .rejects.toBeInstanceOf(OperationAbandonedError);

    expect(blobs.uploads).toBe(1); // it did go up, and it stays up
    expect(commits.n).toBe(0);
  });

  it("uploads nothing at all when the signal was already aborted", async () => {
    const blobs = new FakeBlobs();
    const files = new AttachmentService(await openWorkspace(), blobs, { cache: new MemoryBlobCache() });
    await files.attach(null, "a.txt", bytes("alpha"));

    await expect(files.uploadPending({ signal: AbortSignal.abort() }))
      .rejects.toBeInstanceOf(OperationAbandonedError);

    expect(blobs.uploads).toBe(0); // a stop asked for up front does not get one more blob in first
    expect(await files.pendingUploadCount()).toBe(1);
  });

  it("keeps the caller's own abort reason alongside what the safe point says", async () => {
    // The two say different things and both are wanted: the caller's reason is why they stopped, and the safe
    // point's is what that left behind. Replacing one with the other loses half the story.
    const files = new AttachmentService(await openWorkspace(), new FakeBlobs(), { cache: new MemoryBlobCache() });
    await files.attach(null, "a.txt", bytes("alpha"));
    const stop = new AbortController();
    stop.abort("the user navigated away");

    const abandoned = (await files
      .uploadPending({ signal: stop.signal })
      .catch((e: unknown) => e)) as OperationAbandonedError;

    expect(abandoned.abortReason).toBe("the user navigated away");
    expect(abandoned.message).toContain("Stopped before uploading the remaining attachments");
  });

  it("is unaffected by a signal that was never aborted", async () => {
    const blobs = new FakeBlobs();
    const files = new AttachmentService(await openWorkspace(), blobs, { cache: new MemoryBlobCache() });
    await files.attach(null, "a.txt", bytes("alpha"));

    expect(await files.uploadPending({ signal: new AbortController().signal })).toBe(1);
    expect(blobs.uploads).toBe(1);
  });

  it("commitWithAttachments uploads before it commits", async () => {
    const order: string[] = [];
    const blobs = new FakeBlobs();
    const watching: BlobTransport = {
      putBlob: async (b) => {
        order.push("upload");
        return blobs.putBlob(b);
      },
      getBlob: (h) => blobs.getBlob(h),
    };
    const ws = await openWorkspace();
    const commit = ws.commitWithRebase.bind(ws);
    ws.commitWithRebase = async (message: string, policy?: string) => {
      order.push("commit");
      return policy === undefined ? commit(message) : commit(message, policy);
    };
    const files = new AttachmentService(ws, watching, { cache: new MemoryBlobCache() });
    await files.attach(null, "a.txt", bytes("alpha"));

    const { uploaded } = await files.commitWithAttachments("with an attachment");

    expect(uploaded).toBe(1);
    expect(order).toEqual(["upload", "commit"]); // a reference must never reach the server before its bytes
  });

  it("fetches an attachment it never had, and caches it", async () => {
    const blobs = new FakeBlobs();
    const hash = await blobs.putBlob(bytes("from someone else"));
    const files = new AttachmentService(await openWorkspace(), blobs, { cache: new MemoryBlobCache() });
    const theirs = { id: "f1", name: "theirs.txt", folderId: null, blobHash: hash, size: 17, contentType: "text/plain" };

    expect(new TextDecoder().decode(await files.open(theirs))).toBe("from someone else");
    expect(await files.isPendingUpload(theirs)).toBe(false); // it came from the server, so it is not pending

    blobs.stored.clear(); // the second read must not need the server
    expect(new TextDecoder().decode(await files.open(theirs))).toBe("from someone else");
  });

  it("reports a reference nobody can serve as its own error", async () => {
    const files = new AttachmentService(await openWorkspace(), new FakeBlobs(), { cache: new MemoryBlobCache() });
    const dangling = { id: "f1", name: "ghost.txt", folderId: null, blobHash: "0".repeat(64), size: 1, contentType: "" };

    await expect(files.open(dangling)).rejects.toBeInstanceOf(BlobUnavailableError);
    await expect(files.open(dangling)).rejects.toThrow(/may not have pushed yet/);
  });

  it("fails the upload rather than commit a reference to differently-addressed content", async () => {
    // The failure this guards is silent and permanent: a server that files bytes under another name leaves every
    // reference dangling, and nothing about the project looks wrong until someone opens the file.
    const liar: BlobTransport = { putBlob: async () => "f".repeat(64), getBlob: async () => null };
    const files = new AttachmentService(await openWorkspace(), liar, { cache: new MemoryBlobCache() });
    await files.attach(null, "a.txt", bytes("alpha"));

    await expect(files.uploadPending()).rejects.toThrow(/disagree about content addressing/);
  });

  it("replaces the bytes behind an attachment, keeping the node", async () => {
    const ws = await openWorkspace();
    const files = new AttachmentService(ws, new FakeBlobs(), { cache: new MemoryBlobCache() });
    const first = await files.attach(null, "draft.txt", bytes("v1"));

    const second = await files.replace(first, bytes("version two"));

    expect(second.id).toBe(first.id); // the same node
    expect(second.blobHash).not.toBe(first.blobHash);
    expect(second.size).toBe(11);
    expect(new TextDecoder().decode(await files.open(second))).toBe("version two");
    expect(new TextDecoder().decode(await files.open(first))).toBe("v1"); // the old content is not destroyed
  });

  it("removes the reference and leaves the content alone", async () => {
    const ws = await openWorkspace();
    const blobs = new FakeBlobs();
    const files = new AttachmentService(ws, blobs, { cache: new MemoryBlobCache() });
    const attached = await files.attach(null, "gone.txt", bytes("still here"));
    await files.uploadPending();

    await files.remove(attached);

    expect(await files.list()).toHaveLength(0);
    expect(await blobs.getBlob(attached.blobHash)).not.toBeNull(); // GC's job, not the client's
  });

  it("lists by folder, and reports what the project references", async () => {
    const ws = await openWorkspace();
    const files = new AttachmentService(ws, new FakeBlobs(), { cache: new MemoryBlobCache() });
    await files.attach("folder-a", "one.txt", bytes("1"));
    await files.attach("folder-b", "two.txt", bytes("2"));

    expect((await files.list("folder-a")).map((a) => a.name)).toEqual(["one.txt"]);
    expect(await files.list()).toHaveLength(2);
    expect(referencedHashes(await ws.project()).size).toBe(2);
    expect(attachmentsIn(await ws.project(), "folder-b").map((a) => a.name)).toEqual(["two.txt"]);
  });

  it("evicts only content no File node references, never a pending upload", async () => {
    const ws = await openWorkspace();
    const files = new AttachmentService(ws, new FakeBlobs(), { cache: new MemoryBlobCache() });
    const kept = await files.attach(null, "kept.txt", bytes("keep me"));
    const dropped = await files.attach(null, "dropped.txt", bytes("drop me"));
    await files.remove(dropped);

    const evicted = await files.evictUnreferenced();

    expect(evicted).toEqual([dropped.blobHash]);
    expect(new TextDecoder().decode(await files.open(kept))).toBe("keep me"); // still cached, still pending
    expect(await files.isPendingUpload(kept)).toBe(true);
  });

  it("counts the bytes it is holding", async () => {
    const files = new AttachmentService(await openWorkspace(), new FakeBlobs(), { cache: new MemoryBlobCache() });
    await files.attach(null, "a", bytes("12345"));
    expect(await files.cacheBytes()).toBe(5);
  });
});

describe("moving a file between folders", () => {
  /**
   * The one containment model here that never needed a `reparent` operation, and why.
   *
   * EMF and Rubric store the containment edge on the *parent*, as a list of children. A move therefore writes two
   * different owner elements, the pairwise detector has no shared key, and two authors moving one node produce
   * operations that look unrelated — which is the whole reason `ReparentOperation` exists. `container` stores the
   * edge on the *child*, pointing up, so a move is one write to one feature of one element and two of them pair on
   * the rule the detector has always had.
   *
   * Asserted rather than assumed, because "it already works" is a claim, and the Java side proves the merge half
   * of it in `ConcurrentDirectoryMovesAreGradedTest`.
   */
  it("is one operation, on the file rather than on either folder", async () => {
    const blobs = new FakeBlobs();
    const files = new AttachmentService(await openWorkspace(), blobs, { cache: new MemoryBlobCache() });
    const attached = await files.attach("folder-a", "notes.txt", bytes("hello"), "text/plain");

    const ops = moveFileOps(attached, "folder-b") as Record<string, unknown>[];

    expect(ops).toHaveLength(1);
    const [op] = ops;
    expect(op).toBeDefined();
    expect(op?.op).toBe("singleRef");
    expect(op?.element).toBe(attached.id); // the file, not either folder — this is what makes two pairable
    expect(op?.feature).toBe("container");
    expect(op?.oldValue).toBe("folder-a"); // faithful, so the reverse restores the folder it actually left
    expect(op?.newValue).toBe("folder-b");
  });

  it("moves the reference and leaves the bytes exactly where they were", async () => {
    const blobs = new FakeBlobs();
    const files = new AttachmentService(await openWorkspace(), blobs, { cache: new MemoryBlobCache() });
    const attached = await files.attach("folder-a", "notes.txt", bytes("hello"), "text/plain");

    const moved = await files.move(attached, "folder-b");

    expect(moved.folderId).toBe("folder-b");
    expect(moved.blobHash).toBe(attached.blobHash); // content addressing: where a file sits and what it holds are unrelated
    expect(await files.list("folder-b")).toHaveLength(1);
    expect(await files.list("folder-a")).toHaveLength(0);
    expect(new TextDecoder().decode(await files.open(moved))).toBe("hello");
  });

  it("moves a file to the root with null", async () => {
    const files = new AttachmentService(await openWorkspace(), new FakeBlobs(), { cache: new MemoryBlobCache() });
    const attached = await files.attach("folder-a", "notes.txt", bytes("hello"), "text/plain");

    const moved = await files.move(attached, null);

    expect(moved.folderId).toBe(null);
    expect((await files.byId(attached.id))?.folderId).toBe(null);
  });

  it("records nothing when the file is already there", async () => {
    const files = new AttachmentService(await openWorkspace(), new FakeBlobs(), { cache: new MemoryBlobCache() });
    const attached = await files.attach("folder-a", "notes.txt", bytes("hello"), "text/plain");

    expect(moveFileOps(attached, "folder-a")).toHaveLength(0);
    expect(await files.move(attached, "folder-a")).toEqual(attached);
  });
});

describe("transportBlobs", () => {
  it("posts the raw bytes and reads back the server's ref", async () => {
    const http = mockFetch({ json: { ref: "a".repeat(64) } });
    const blobs = transportBlobs(new VellumTransport({ baseUrl: "https://vellum.example", fetch: http.fetch }));

    expect(await blobs.putBlob(bytes("payload"))).toBe("a".repeat(64));
    expect(http.last().method).toBe("POST");
    expect(http.last().url).toBe("https://vellum.example/blobs");
    expect(http.last().headers["Content-Type"]).toBe("application/octet-stream");
  });

  it("treats a 404 as absent rather than an error", async () => {
    const http = mockFetch({ status: 404, json: { error: "no such blob" } });
    const blobs = transportBlobs(new VellumTransport({ baseUrl: "https://vellum.example", fetch: http.fetch }));

    expect(await blobs.getBlob("b".repeat(64))).toBeNull();
  });

  it("still raises a real failure", async () => {
    const http = mockFetch({ status: 403, json: { error: "forbidden" } });
    const blobs = transportBlobs(new VellumTransport({ baseUrl: "https://vellum.example", fetch: http.fetch }));

    await expect(blobs.getBlob("c".repeat(64))).rejects.toThrow(/forbidden/);
  });

  it("rejects a reply with no ref rather than recording an empty hash", async () => {
    const http = mockFetch({ json: {} });
    const blobs = transportBlobs(new VellumTransport({ baseUrl: "https://vellum.example", fetch: http.fetch }));

    await expect(blobs.putBlob(bytes("x"))).rejects.toThrow(/without a content-addressed ref/);
  });
});
