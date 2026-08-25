import { decodeHeader, encodeHeader, type PendingLogHeader, type PendingLogStore } from "./store.js";
import { decodeAll, encodeRecord } from "./records.js";
import { WorkspaceBusyError } from "../errors.js";

/**
 * The real browser {@link PendingLogStore}: the durable pending-op log over an **OPFS synchronous access handle** — the
 * browser's `FileChannel` equivalent, and the only web primitive that satisfies the seam's synchronous
 * durable-before-return contract (ADR 0015 phase 2). Sync access handles are available **only inside a Web Worker**, so
 * the offline engine runs there; opening the handles is async ({@link open}), but every subsequent operation is
 * synchronous, mirroring the desktop `FilePendingLog`.
 *
 * <p>Layout mirrors the filesystem store: a `pending.log` (length-prefixed op records) and a `header` file (JSON), both
 * under one OPFS directory. Two fsync policies: per-record (`syncEach`, the default — each append durable before it
 * returns) or group-commit (append writes; {@link flush} fsyncs), exactly as `DurablePendingLog`.
 */
export class OpfsPendingLogStore implements PendingLogStore {
  private unsynced = false;

  private constructor(
    private readonly log: SyncAccessHandle,
    private readonly header: SyncAccessHandle,
    private logSize: number,
    private readonly syncEach: boolean,
  ) {}

  /**
   * Opens (creating if absent) the durable log for `name` under the origin's private file system. Must be called from a
   * Web Worker — sync access handles are unavailable on the main thread. `syncEach` selects the fsync policy.
   */
  static async open(name: string, options: { syncEach?: boolean } = {}): Promise<OpfsPendingLogStore> {
    const root = await getOpfsRoot();
    const dir = await root.getDirectoryHandle(name, { create: true });
    const logHandle = await openSyncAccess(dir, "pending.log", name);
    let headerHandle;
    try {
      headerHandle = await openSyncAccess(dir, "header", name);
    } catch (error) {
      logHandle.close(); // don't leak the log handle if the header can't be opened
      throw error;
    }
    return new OpfsPendingLogStore(logHandle, headerHandle, logHandle.getSize(), options.syncEach ?? true);
  }

  append(record: Uint8Array): void {
    const framed = encodeRecord(record);
    this.log.write(framed, { at: this.logSize }); // whole record in one write: a torn tail is only ever the last record
    this.logSize += framed.length;
    if (this.syncEach) {
      this.log.flush();
    } else {
      this.unsynced = true; // durable to a worker restart; fsync batched to flush()
    }
  }

  flush(): void {
    if (this.unsynced) {
      this.log.flush();
      this.unsynced = false;
    }
  }

  readAll(): Uint8Array[] {
    const size = this.log.getSize();
    const buffer = new Uint8Array(size);
    if (size > 0) this.log.read(buffer, { at: 0 });
    return decodeAll(buffer).map((view) => view.slice());
  }

  clear(): void {
    this.log.truncate(0);
    this.log.flush();
    this.logSize = 0;
    this.unsynced = false;
  }

  writeHeader(header: PendingLogHeader): void {
    const bytes = encodeHeader(header);
    this.header.truncate(0);
    this.header.write(bytes, { at: 0 });
    this.header.flush();
  }

  readHeader(): PendingLogHeader | null {
    const size = this.header.getSize();
    const buffer = new Uint8Array(size);
    if (size > 0) this.header.read(buffer, { at: 0 });
    return decodeHeader(buffer);
  }

  close(): void {
    this.log.close();
    this.header.close();
  }
}

/**
 * Whether OPFS is reachable here (its directory API is present). This is a coarse gate — the definitive check is that a
 * file handle exposes `createSyncAccessHandle`, which {@link OpfsPendingLogStore.open} verifies, since that method
 * exists only in a Worker context.
 */
export function opfsSyncAccessSupported(): boolean {
  const nav = (globalThis as { navigator?: { storage?: { getDirectory?: unknown } } }).navigator;
  return typeof nav?.storage?.getDirectory === "function";
}

async function getOpfsRoot(): Promise<DirectoryHandleLike> {
  const nav = (globalThis as { navigator?: { storage?: { getDirectory?: () => Promise<DirectoryHandleLike> } } })
    .navigator;
  const getDirectory = nav?.storage?.getDirectory;
  if (!getDirectory) {
    throw new Error("OPFS is unavailable — the durable pending log needs a browser Worker with origin private storage");
  }
  return getDirectory.call(nav.storage);
}

async function openSyncAccess(dir: DirectoryHandleLike, fileName: string, workspaceName: string): Promise<SyncAccessHandle> {
  const fileHandle = await dir.getFileHandle(fileName, { create: true });
  if (typeof fileHandle.createSyncAccessHandle !== "function") {
    throw new Error("synchronous access handles are unavailable — the offline engine must run in a Web Worker");
  }
  try {
    return await fileHandle.createSyncAccessHandle();
  } catch (error) {
    // OPFS sync access handles are exclusive per file per origin: a second live worker for the same workspace cannot
    // acquire one while the first holds it. Surface that as the typed single-writer error, not an opaque DOMException.
    if (isExclusiveAccessError(error)) {
      throw new WorkspaceBusyError(
        `workspace "${workspaceName}" is already open in another tab or worker (its durable log is single-writer)`,
        error,
      );
    }
    throw error;
  }
}

/**
 * Whether `error` is the OPFS "a sync access handle / writable stream is already open on this file" rejection — the
 * signal that another live worker of this origin holds the workspace's durable log. Detected by DOMException name
 * (`NoModificationAllowedError` / `InvalidStateError`, which browsers use here) or, as a fallback, the characteristic
 * message. Exported for unit testing the classification without a real OPFS handle.
 */
export function isExclusiveAccessError(error: unknown): boolean {
  if (!error || typeof error !== "object") {
    return false;
  }
  const name = (error as { name?: string }).name;
  if (name === "NoModificationAllowedError" || name === "InvalidStateError") {
    return true;
  }
  const message = String((error as { message?: string }).message ?? "");
  return /another open (access handle|writable stream)/i.test(message);
}

// Minimal structural types for the OPFS sync-access API, so this compiles independently of the DOM lib's version
// (the sync access handle was added to lib.dom.d.ts relatively late). At runtime these are the native browser objects.

interface SyncAccessHandle {
  read(buffer: Uint8Array, options?: { at?: number }): number;
  write(buffer: Uint8Array, options?: { at?: number }): number;
  truncate(newSize: number): void;
  getSize(): number;
  flush(): void;
  close(): void;
}

interface FileHandleLike {
  createSyncAccessHandle?: () => Promise<SyncAccessHandle>;
}

interface DirectoryHandleLike {
  getDirectoryHandle(name: string, options?: { create?: boolean }): Promise<DirectoryHandleLike>;
  getFileHandle(name: string, options?: { create?: boolean }): Promise<FileHandleLike>;
}
