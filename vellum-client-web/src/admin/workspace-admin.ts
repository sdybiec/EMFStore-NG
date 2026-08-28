import type { WorkspaceRegistry, WorkspaceEntry } from "../workspace/registry.js";
import type { WorkspaceStore } from "../workspace/store.js";
import type { WorkspaceFacade } from "../runtime/facade.js";
import type { WorkspaceUsage, CommitStatus } from "../runtime/workspace-host.js";
import { type StorageReport, forgetAllWorkspaces, resetWorkspaces, workspaceUsage } from "../runtime/facade.js";
import { SettingsStore } from "../workspace/settings.js";
import { ConflictPolicyStore } from "../workspace/conflict-policy.js";
import { ConnectivityMonitor, type ConnectivityListener } from "../net/connectivity.js";
import type { SessionStore } from "../auth/session.js";
import { clearReadCache } from "../sw/read-cache.js";

/**
 * The unifying **`WorkspaceAdmin`** facade (ADR 0016, FO-0) — the single named object for managing a browser client's
 * local state, the mirror of the Java kit's admin surface. Phases 1–5 landed the capabilities as `WorkspaceFacade`
 * methods, free functions, and stores; this composes them behind one object so an app has one place to inspect, reset,
 * bound, and configure everything, and one mental model that transfers to the desktop kit.
 *
 * <p>It owns the cross-project pieces — the {@link WorkspaceRegistry}, the {@link WorkspaceStore}, and the persisted
 * {@link ConflictPolicyStore} / {@link SettingsStore} / {@link ConnectivityMonitor} — and reaches each project's own
 * worker through a caller-supplied {@link WorkspaceAdminDeps.facadeFor} resolver, since each workspace runs in its own
 * Web Worker and the app owns worker lifecycle. The **safety tiering** the ADR calls for is explicit here:
 * {@link clearCaches} drops only re-fetchable derived state, while {@link revert} / {@link forget} / {@link reset} are
 * the destructive levers — pair them with {@link hasUnsyncedWork} / {@link hasAnyUnsyncedWork}.
 */

/** What {@link WorkspaceAdmin} needs. Only `registry`, `store`, and `facadeFor` are required; the rest default. */
export interface WorkspaceAdminDeps {
  registry: WorkspaceRegistry;
  store: WorkspaceStore;
  /** Resolves a project's per-worker {@link WorkspaceFacade} (the app owns worker lifecycle). Sync or async. */
  facadeFor: (projectId: string) => WorkspaceFacade | Promise<WorkspaceFacade>;
  /** The persisted settings store; defaults to a {@link SettingsStore} over `store`. */
  settings?: SettingsStore;
  /** The persisted conflict-policy store; defaults to a {@link ConflictPolicyStore} over `settings`. */
  conflictPolicy?: ConflictPolicyStore;
  /** The reachability signal; defaults to a fresh {@link ConnectivityMonitor} (starts `"online"`). */
  connectivity?: ConnectivityMonitor;
  /** The session client to sign out (`VellumClient` satisfies it). Optional. */
  client?: { logout(): Promise<void> };
  /** The opt-in session store to clear on sign-out. Optional. */
  sessionStore?: SessionStore;
  /** Drops derived caches (the read cache, …). Defaults to {@link clearReadCache} (guarded, safe outside a browser). */
  clearCaches?: () => Promise<void>;
  /**
   * The origin's quota probe, forwarded to {@link workspaceUsage}. Defaults to `navigator.storage.estimate()` where
   * the browser offers it, and is omitted otherwise — which is why it is injectable: without this, the
   * storage-pressure path (read the estimate, shed under it) cannot be exercised anywhere but a real browser, and a
   * policy that decides what to delete is not one to leave untested.
   */
  estimate?: () => Promise<{ usage?: number; quota?: number }>;
}

/** Options for {@link WorkspaceAdmin.reset}. */
export interface WorkspaceResetOptions {
  /** Also sign out (logout + clear the session store) as part of the factory reset. */
  signOut?: boolean;
}

export class WorkspaceAdmin {
  /** The persisted per-project override + workspace-default merge policy. */
  readonly conflictPolicy: ConflictPolicyStore;
  /** The persisted client settings key/value store. */
  readonly settings: SettingsStore;
  /** The reachability signal (`online` / `offline` / `checking`). */
  readonly connectivity: ConnectivityMonitor;

  constructor(private readonly deps: WorkspaceAdminDeps) {
    this.settings = deps.settings ?? new SettingsStore(deps.store);
    this.conflictPolicy = deps.conflictPolicy ?? new ConflictPolicyStore(this.settings);
    this.connectivity = deps.connectivity ?? new ConnectivityMonitor();
  }

  // ---- Inspect -------------------------------------------------------------------------------------------------------

  /** The catalog of locally checked-out projects. */
  list(): Promise<WorkspaceEntry[]> {
    return this.deps.registry.list();
  }

  /** Whether a specific project has uncommitted local edits. */
  async hasUnsyncedWork(projectId: string): Promise<boolean> {
    return (await this.facade(projectId)).hasPending();
  }

  /** Whether **any** locally-opened project has uncommitted edits (a scan — one worker round-trip per project). */
  async hasAnyUnsyncedWork(): Promise<boolean> {
    for (const entry of await this.deps.registry.list()) {
      if (await (await this.facade(entry.projectId)).hasPending()) return true;
    }
    return false;
  }

  /** A whole-workspace storage report: per-project snapshot bytes, registry bytes, and the origin's quota estimate. */
  usage(): Promise<StorageReport> {
    return workspaceUsage(
      this.deps.registry,
      this.deps.store,
      this.deps.estimate ? { estimate: this.deps.estimate } : {},
    );
  }

  /** The per-workspace accounting for one project (pending ops/bytes + snapshot size). */
  async usageOf(projectId: string): Promise<WorkspaceUsage> {
    return (await this.facade(projectId)).usage();
  }

  /** The in-flight (unconfirmed) commit state for a project, or null when none is outstanding (ADR 0016 FO-3). */
  async pendingCommit(projectId: string): Promise<CommitStatus | null> {
    return (await this.facade(projectId)).pendingCommit();
  }

  /**
   * Clears a project's **stuck** in-flight commit token, keeping its pending edits — the manual "recover stuck sync"
   * lever, mirroring the Java kit. Hazardous (see {@link WorkspaceFacade.clearStuckCommit}); returns whether one cleared.
   */
  async clearStuckCommit(projectId: string): Promise<boolean> {
    return (await this.facade(projectId)).clearStuckCommit();
  }

  // ---- Reset (safety-tiered) -----------------------------------------------------------------------------------------

  /** Drops **derived** caches only (the read cache, …) — safe; never touches uncommitted edits. */
  clearCaches(): Promise<void> {
    return (this.deps.clearCaches ?? (() => clearReadCache()))();
  }

  /** Discards a project's uncommitted edits, keeping the checkout (destructive — guard with {@link hasUnsyncedWork}). */
  async revert(projectId: string): Promise<void> {
    await (await this.facade(projectId)).revert();
  }

  /** Forgets one project **atomically**: drops its worker state and its registry entry. */
  async forget(projectId: string): Promise<void> {
    await (await this.facade(projectId)).forget();
    await this.deps.registry.remove(projectId); // idempotent — guarantees the catalog entry goes even for a plain facade
  }

  /** Forgets every locally checked-out project. */
  forgetAll(): Promise<string[]> {
    return forgetAllWorkspaces(this.deps.registry, (projectId) => this.forgetWorker(projectId));
  }

  /**
   * Factory-resets the local workspace: forget every project, wipe the store (registry + snapshots + settings), and
   * clear derived caches. The most destructive lever — it drops uncommitted edits — so gate it behind
   * {@link hasAnyUnsyncedWork}. Pass `{ signOut: true }` to also sign out. Returns the forgotten project ids.
   */
  async reset(options: WorkspaceResetOptions = {}): Promise<string[]> {
    const forgotten = await resetWorkspaces(this.deps.registry, this.deps.store, (projectId) => this.forgetWorker(projectId), {
      clearCaches: () => this.clearCaches(),
    });
    if (options.signOut) {
      await this.signOut();
    }
    return forgotten;
  }

  // ---- Session -------------------------------------------------------------------------------------------------------

  /**
   * Signs out: logs out the client (best-effort) and clears the opt-in session store. Pass `{ purge: true }` to also
   * {@link reset} the local workspace (the shared-device case) rather than keep it for the next login.
   */
  async signOut(options: { purge?: boolean } = {}): Promise<void> {
    if (options.purge) {
      await this.reset(); // reset first (needs the workspace), then the sign-out below clears the session
    }
    await this.deps.client?.logout();
    await this.deps.sessionStore?.clear();
  }

  // ---- Events --------------------------------------------------------------------------------------------------------

  /** Subscribes to connectivity changes. Returns an unsubscribe function. */
  onConnectivityChange(listener: ConnectivityListener): () => void {
    return this.connectivity.subscribe(listener);
  }

  // ---- internals -----------------------------------------------------------------------------------------------------

  private async facade(projectId: string): Promise<WorkspaceFacade> {
    return Promise.resolve(this.deps.facadeFor(projectId));
  }

  /** Drops one project's worker state only (the registry entry is swept by the caller — forgetAll/reset). */
  private async forgetWorker(projectId: string): Promise<void> {
    await (await this.facade(projectId)).forget();
  }
}

/** Builds a {@link WorkspaceAdmin} over its dependencies. */
export function workspaceAdmin(deps: WorkspaceAdminDeps): WorkspaceAdmin {
  return new WorkspaceAdmin(deps);
}
