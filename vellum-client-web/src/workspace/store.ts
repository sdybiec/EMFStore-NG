/**
 * The browser realization of the Java `WorkspaceStore` seam (ADR 0015 phases 2.1/2), at the **blob** level: durable
 * storage for the workspace registry (servers, checked-out project handles, tokenless sessions) and each project's
 * materialized base-state snapshot. The transpiled offline engine's `WorkspaceStore` adapter serializes the `Workspace`
 * and each `Project` to bytes (via `WireCodec`) and drives this store; the store persists opaque blobs and never
 * interprets them — the same op↔bytes boundary the pending log uses.
 *
 * <p>Unlike the pending log, this seam is **asynchronous**: registry and snapshot I/O happen at coarse checkpoints
 * (app load, checkout, share, remove), not per-operation, so it maps naturally to **IndexedDB** ({@link
 * IndexedDbWorkspaceStore}) — structured, transactional, generous quota — rather than an OPFS sync handle. The engine
 * bridges its synchronous `Workspace` view to this async store by holding the registry in memory and flushing at those
 * checkpoints. {@link MemoryWorkspaceStore} is the in-memory implementation for tests and non-persistent hosts.
 *
 * <p>A project's per-slot key is minted by {@link #projectSlot}; snapshots are addressed by it, mirroring
 * `ProjectSpaceHandle.stateKey`. The durable pending-op log for a project is a separate store (OPFS); {@link
 * #deleteProject} drops the snapshot, and the engine drops the matching pending log alongside it.
 */
export interface WorkspaceStore {
  /** Reads the persisted workspace registry blob, or null if none has been written (a fresh workspace). */
  loadRegistry(): Promise<Uint8Array | null>;
  /** Persists the workspace registry blob, replacing any prior one. Never contains a session token (spec §13.2). */
  saveRegistry(bytes: Uint8Array): Promise<void>;
  /** Reads the persisted client-settings blob (conflict policy, prefs), or null if none has been written. */
  loadSettings(): Promise<Uint8Array | null>;
  /** Persists the client-settings blob, replacing any prior one. Client-held config only — never a session token. */
  saveSettings(bytes: Uint8Array): Promise<void>;
  /** Reads a project's materialized base-state snapshot blob by its slot key, or null if absent. */
  readSnapshot(stateKey: string): Promise<Uint8Array | null>;
  /** Writes a project's materialized base-state snapshot blob by its slot key, replacing any prior one. */
  writeSnapshot(stateKey: string, bytes: Uint8Array): Promise<void>;
  /** Drops a project's snapshot from the store (local-only workspace removal). Best-effort; absent is a no-op. */
  deleteProject(stateKey: string): Promise<void>;
  /** The opaque slot key for a project — what {@link ProjectSpaceHandle}.stateKey carries and snapshots are keyed by. */
  projectSlot(projectId: string): string;
  /**
   * Wipes the **entire** store — the registry blob and every project snapshot — leaving it empty but still usable (a
   * fresh workspace). The whole-store counterpart to per-project {@link deleteProject}; the store side of
   * `WorkspaceAdmin.reset` (ADR 0016). The durable pending logs live in a separate store (OPFS) and are dropped by the
   * caller's per-project forgets, so a full factory reset composes this with those (see `resetWorkspaces`).
   */
  reset(): Promise<void>;
  /** Releases the store's resources. Idempotent for callers. */
  close(): void;
}

/**
 * In-memory {@link WorkspaceStore} — no persistence. Used in tests and as a fallback where IndexedDB is unavailable.
 * Stores detached copies so a caller mutating a written or returned buffer cannot corrupt the store.
 */
export class MemoryWorkspaceStore implements WorkspaceStore {
  private registry: Uint8Array | null = null;
  private settings: Uint8Array | null = null;
  private readonly snapshots = new Map<string, Uint8Array>();
  private open = true;

  async loadRegistry(): Promise<Uint8Array | null> {
    return this.registry ? this.registry.slice() : null;
  }

  async saveRegistry(bytes: Uint8Array): Promise<void> {
    this.requireOpen();
    this.registry = bytes.slice();
  }

  async loadSettings(): Promise<Uint8Array | null> {
    return this.settings ? this.settings.slice() : null;
  }

  async saveSettings(bytes: Uint8Array): Promise<void> {
    this.requireOpen();
    this.settings = bytes.slice();
  }

  async readSnapshot(stateKey: string): Promise<Uint8Array | null> {
    const found = this.snapshots.get(stateKey);
    return found ? found.slice() : null;
  }

  async writeSnapshot(stateKey: string, bytes: Uint8Array): Promise<void> {
    this.requireOpen();
    this.snapshots.set(stateKey, bytes.slice());
  }

  async deleteProject(stateKey: string): Promise<void> {
    this.snapshots.delete(stateKey);
  }

  projectSlot(projectId: string): string {
    return projectId;
  }

  async reset(): Promise<void> {
    this.requireOpen();
    this.snapshots.clear();
    this.registry = null;
    this.settings = null;
  }

  close(): void {
    this.open = false;
  }

  /** Whether the store is still open (test/introspection aid). */
  isOpen(): boolean {
    return this.open;
  }

  private requireOpen(): void {
    if (!this.open) throw new Error("workspace store is closed");
  }
}
