/**
 * Where an attachment's bytes live on this device.
 *
 * The cache is not an optimization; it is what makes attaching a file offline possible at all. `attach` hashes the
 * bytes and records a `File` node immediately, but the content cannot be uploaded until there is a network — so
 * between those two moments the *only* copy of the user's file is here. That is why {@link IndexedDbBlobCache}
 * exists and is the default for a real app: a memory cache loses the file on reload, and the reference that
 * survives in the pending log would then point at bytes nobody has.
 */

/** Content-addressed byte storage, keyed by the lowercase-hex SHA-256 of the content. */
export interface BlobCache {
  /** The cached bytes for `hash`, or null when this device does not have them. */
  get(hash: string): Promise<Uint8Array | null>;
  /** Stores `bytes` under `hash`. Idempotent — the same content addresses the same entry. */
  put(hash: string, bytes: Uint8Array): Promise<void>;
  /** Whether this device holds the content for `hash`. */
  has(hash: string): Promise<boolean>;
  /** Drops one entry. Idempotent. */
  delete(hash: string): Promise<void>;
  /** Every hash held. */
  hashes(): Promise<string[]>;
  /** The total bytes held — for a storage report, and for the eviction decision in cookbook recipe 12. */
  size(): Promise<number>;
  /** Drops every entry. */
  clear(): Promise<void>;
}

/** An in-memory {@link BlobCache} — for tests, and for a host with no IndexedDB. Survives nothing. */
export class MemoryBlobCache implements BlobCache {
  private readonly entries = new Map<string, Uint8Array>();

  async get(hash: string): Promise<Uint8Array | null> {
    const found = this.entries.get(hash);
    return found ? new Uint8Array(found) : null; // a copy: callers must not mutate the cache through a read
  }

  async put(hash: string, bytes: Uint8Array): Promise<void> {
    this.entries.set(hash, new Uint8Array(bytes));
  }

  async has(hash: string): Promise<boolean> {
    return this.entries.has(hash);
  }

  async delete(hash: string): Promise<void> {
    this.entries.delete(hash);
  }

  async hashes(): Promise<string[]> {
    return [...this.entries.keys()];
  }

  async size(): Promise<number> {
    let total = 0;
    for (const bytes of this.entries.values()) total += bytes.byteLength;
    return total;
  }

  async clear(): Promise<void> {
    this.entries.clear();
  }
}

/** The slice of IndexedDB this uses — narrowed so the store is testable against a fake and typed without `lib.dom`. */
interface IdbFactoryLike {
  open(name: string, version?: number): IDBOpenDBRequest;
}

const STORE = "blobs";

/**
 * An IndexedDB {@link BlobCache} — the durable one, and the right default in a browser. Attachments are the one
 * kind of local state that cannot be re-derived: a pending `File` node whose bytes were only ever in memory is a
 * dangling reference after a reload, which is a worse outcome than refusing the attach.
 *
 * One object store keyed by hash, holding `{ hash, bytes, size }`. Sizes are stored alongside so {@link size} does
 * not have to read every blob back to add them up.
 */
export class IndexedDbBlobCache implements BlobCache {
  private constructor(private readonly db: IDBDatabase) {}

  /** Opens (and creates on first use) the blob store. */
  static async open(name = "vellum-blobs", factory?: IdbFactoryLike): Promise<IndexedDbBlobCache> {
    const idb = factory ?? (globalThis as { indexedDB?: IdbFactoryLike }).indexedDB;
    if (!idb) {
      throw new Error("IndexedDB is unavailable — pass a MemoryBlobCache explicitly for this host");
    }
    const request = idb.open(name, 1);
    const db = await new Promise<IDBDatabase>((resolve, reject) => {
      request.onupgradeneeded = () => {
        const upgrading = request.result;
        if (!upgrading.objectStoreNames.contains(STORE)) {
          upgrading.createObjectStore(STORE, { keyPath: "hash" });
        }
      };
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error ?? new Error("cannot open the blob cache"));
    });
    return new IndexedDbBlobCache(db);
  }

  async get(hash: string): Promise<Uint8Array | null> {
    const row = await this.read<{ bytes: ArrayBuffer } | undefined>((store) => store.get(hash));
    return row ? new Uint8Array(row.bytes) : null;
  }

  async put(hash: string, bytes: Uint8Array): Promise<void> {
    // Store a plain ArrayBuffer: a Uint8Array view over a larger buffer would round-trip the whole buffer.
    const copy = bytes.slice().buffer;
    await this.write((store) => store.put({ hash, bytes: copy, size: bytes.byteLength }));
  }

  async has(hash: string): Promise<boolean> {
    return (await this.read<unknown>((store) => store.getKey(hash))) !== undefined;
  }

  async delete(hash: string): Promise<void> {
    await this.write((store) => store.delete(hash));
  }

  async hashes(): Promise<string[]> {
    return (await this.read<string[]>((store) => store.getAllKeys())) as string[];
  }

  async size(): Promise<number> {
    const rows = await this.read<Array<{ size?: number }>>((store) => store.getAll());
    return rows.reduce((total, row) => total + (row.size ?? 0), 0);
  }

  async clear(): Promise<void> {
    await this.write((store) => store.clear());
  }

  /** Closes the database handle. */
  close(): void {
    this.db.close();
  }

  private read<T>(run: (store: IDBObjectStore) => IDBRequest): Promise<T> {
    return this.run<T>("readonly", run);
  }

  private write<T>(run: (store: IDBObjectStore) => IDBRequest): Promise<T> {
    return this.run<T>("readwrite", run);
  }

  private run<T>(mode: IDBTransactionMode, run: (store: IDBObjectStore) => IDBRequest): Promise<T> {
    return new Promise<T>((resolve, reject) => {
      const tx = this.db.transaction(STORE, mode);
      const request = run(tx.objectStore(STORE));
      request.onsuccess = () => resolve(request.result as T);
      request.onerror = () => reject(request.error ?? new Error("blob cache request failed"));
      tx.onabort = () => reject(tx.error ?? new Error("blob cache transaction aborted"));
    });
  }
}
