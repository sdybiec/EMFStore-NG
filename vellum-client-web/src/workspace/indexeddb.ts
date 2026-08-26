import type { WorkspaceStore } from "./store.js";

const REGISTRY_STORE = "registry";
const SNAPSHOT_STORE = "snapshots";
const REGISTRY_KEY = "registry"; // the registry is a single record under a fixed key
const SETTINGS_KEY = "settings"; // client settings (conflict policy, prefs) share the registry object store, own key

/**
 * The real browser {@link WorkspaceStore}: the workspace registry and per-project base-state snapshots in **IndexedDB**
 * (ADR 0015 phase 2). Two object stores — `registry` (a single blob) and `snapshots` (blobs keyed by slot key). Async
 * throughout, which suits the coarse checkpoints the workspace layer writes at; the durable pending-op log is a
 * separate, synchronous OPFS store (`OpfsPendingLogStore`).
 *
 * <p>Works on the main thread or in a Worker. Blobs are opaque `Uint8Array`s — the transpiled engine owns the
 * `Workspace`/`Project` serialization; this store only persists and returns bytes.
 */
export class IndexedDbWorkspaceStore implements WorkspaceStore {
  private constructor(private readonly db: IDBDatabase) {}

  /**
   * Opens (creating and upgrading if needed) the workspace database `dbName`. Pass `factory` to inject an IndexedDB
   * implementation (tests); it defaults to the host's `indexedDB`.
   */
  static async open(dbName: string, options: { factory?: IDBFactory } = {}): Promise<IndexedDbWorkspaceStore> {
    const factory = options.factory ?? (globalThis as { indexedDB?: IDBFactory }).indexedDB;
    if (!factory) {
      throw new Error("IndexedDB is unavailable — the workspace store needs a browser (or an injected factory)");
    }
    const db = await new Promise<IDBDatabase>((resolve, reject) => {
      const request = factory.open(dbName, 1);
      request.onupgradeneeded = () => {
        const upgraded = request.result;
        if (!upgraded.objectStoreNames.contains(REGISTRY_STORE)) upgraded.createObjectStore(REGISTRY_STORE);
        if (!upgraded.objectStoreNames.contains(SNAPSHOT_STORE)) upgraded.createObjectStore(SNAPSHOT_STORE);
      };
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error ?? new Error("cannot open workspace database"));
      request.onblocked = () => reject(new Error("workspace database open blocked by another connection"));
    });
    return new IndexedDbWorkspaceStore(db);
  }

  async loadRegistry(): Promise<Uint8Array | null> {
    return this.get(REGISTRY_STORE, REGISTRY_KEY);
  }

  async saveRegistry(bytes: Uint8Array): Promise<void> {
    return this.put(REGISTRY_STORE, REGISTRY_KEY, bytes);
  }

  async loadSettings(): Promise<Uint8Array | null> {
    return this.get(REGISTRY_STORE, SETTINGS_KEY);
  }

  async saveSettings(bytes: Uint8Array): Promise<void> {
    return this.put(REGISTRY_STORE, SETTINGS_KEY, bytes);
  }

  async readSnapshot(stateKey: string): Promise<Uint8Array | null> {
    return this.get(SNAPSHOT_STORE, stateKey);
  }

  async writeSnapshot(stateKey: string, bytes: Uint8Array): Promise<void> {
    return this.put(SNAPSHOT_STORE, stateKey, bytes);
  }

  async deleteProject(stateKey: string): Promise<void> {
    await this.run(SNAPSHOT_STORE, "readwrite", (store) => store.delete(stateKey));
  }

  projectSlot(projectId: string): string {
    return projectId; // the opaque slot key; snapshots are keyed by it (mirrors ProjectSpaceHandle.stateKey)
  }

  async reset(): Promise<void> {
    // Clear both object stores in one transaction — the database (and this open connection) stays valid, so a factory
    // reset leaves the store immediately reusable without a reopen. Cheaper and less fragile than deleteDatabase, which
    // would also have to contend with other tabs' open connections.
    await new Promise<void>((resolve, reject) => {
      const tx = this.db.transaction([REGISTRY_STORE, SNAPSHOT_STORE], "readwrite");
      tx.objectStore(REGISTRY_STORE).clear();
      tx.objectStore(SNAPSHOT_STORE).clear();
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error ?? new Error("workspace store reset failed"));
      tx.onabort = () => reject(tx.error ?? new Error("workspace store reset aborted"));
    });
  }

  close(): void {
    this.db.close();
  }

  private async get(storeName: string, key: string): Promise<Uint8Array | null> {
    const value = await this.run(storeName, "readonly", (store) => store.get(key));
    if (value == null) return null;
    // Structured clone returns a Uint8Array (or ArrayBuffer, defensively) — normalize to Uint8Array.
    return value instanceof Uint8Array ? value : new Uint8Array(value as ArrayBuffer);
  }

  private async put(storeName: string, key: string, bytes: Uint8Array): Promise<void> {
    // Store a detached copy so a later mutation of the caller's buffer cannot change what was persisted.
    await this.run(storeName, "readwrite", (store) => store.put(bytes.slice(), key));
  }

  /** Runs one request inside a transaction, resolving with its result when the transaction commits. */
  private run<T>(
    storeName: string,
    mode: IDBTransactionMode,
    action: (store: IDBObjectStore) => IDBRequest<T>,
  ): Promise<T> {
    return new Promise<T>((resolve, reject) => {
      const tx = this.db.transaction(storeName, mode);
      const request = action(tx.objectStore(storeName));
      let result: T;
      request.onsuccess = () => {
        result = request.result;
      };
      tx.oncomplete = () => resolve(result);
      tx.onerror = () => reject(tx.error ?? request.error ?? new Error("workspace store transaction failed"));
      tx.onabort = () => reject(tx.error ?? new Error("workspace store transaction aborted"));
    });
  }
}

/** Whether IndexedDB is reachable here. */
export function indexedDbSupported(): boolean {
  return typeof (globalThis as { indexedDB?: unknown }).indexedDB !== "undefined";
}
