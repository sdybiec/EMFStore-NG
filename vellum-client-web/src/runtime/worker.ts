import { serveEngine } from "./host.js";
import type { MessageEndpoint } from "./protocol.js";
import {
  createMergeCoreEngine,
  createWorkspaceSessionEngine,
  openWorkspaceSession,
  MERGE_CORE_MUTATING_METHODS,
  WORKSPACE_SESSION_MUTATING_METHODS,
  type MergeCoreBundle,
} from "./engine.js";
import {
  createWorkspaceHostEngine,
  WORKSPACE_HOST_MUTATING_METHODS,
  type WorkspaceHost,
} from "./workspace-host.js";

/**
 * The Web Worker bootstrap for the transpiled merge engine (ADR 0015 phase 2.7). It stands up the worker's message loop
 * ({@link serveEngine}) over the transpiled {@link MergeCoreBundle}, with `merge` served under the per-workspace write
 * lock. It takes the endpoint and the loaded bundle as parameters — rather than reaching for worker globals — so it
 * type-checks without the WebWorker lib and is exercised directly by the runtime tests.
 *
 * <p>The real worker entry module wires it to the host like so (kept in a comment because `importScripts` / the worker
 * global scope are not in this package's TS lib):
 *
 * <pre>
 *   // vellum-worker.js — the module a `new Worker(url, { type: 'classic' })` loads
 *   importScripts('mergecore.js');                       // registers the goog module `vellum.MergeCoreBundle`
 *   const endpoint = endpointFromWorker(self);           // from ./protocol.js
 *   const bundle = resolveMergeCoreBundle(self.goog);    // from ./engine.js
 *   startMergeCoreWorker({ endpoint, bundle, workspaceId: self.name });
 * </pre>
 */
export interface MergeCoreWorkerOptions {
  /** The message channel to the main thread — `endpointFromWorker(self)` in a real worker, a loopback end in tests. */
  endpoint: MessageEndpoint;
  /** The transpiled engine — `resolveMergeCoreBundle(self.goog)` after `importScripts('mergecore.js')`. */
  bundle: MergeCoreBundle;
  /** The workspace id that scopes the write lock; distinct workspaces serialize independently. */
  workspaceId?: string;
}

/** Serves the transpiled merge engine over the worker's message endpoint, with mutating verbs under the write lock. */
export function startMergeCoreWorker(options: MergeCoreWorkerOptions): void {
  serveEngine(options.endpoint, createMergeCoreEngine(options.bundle), {
    mutatingMethods: MERGE_CORE_MUTATING_METHODS,
    ...(options.workspaceId !== undefined ? { workspaceId: options.workspaceId } : {}),
  });
}

/**
 * The Web Worker bootstrap for a **stateful workspace session** (ADR 0015 phase 2.7): opens a `ProjectSpace`-backed
 * session over the transpiled engine at the given base project/version, then serves its edit → reconcile verbs
 * (`recordAll` / `applyIncoming` / `project` / …) over the message endpoint, with the mutating verbs under the
 * per-workspace write lock. The host drives the server transport around it — fetching the incoming span and passing it
 * to `applyIncoming`, and persisting the session's `project()` / `pending()` to the async stores at checkpoints.
 */
export interface WorkspaceSessionWorkerOptions {
  /** The message channel to the main thread. */
  endpoint: MessageEndpoint;
  /** The transpiled engine — `resolveMergeCoreBundle(self.goog)` after `importScripts('mergecore.js')`. */
  bundle: MergeCoreBundle;
  /** The project the workspace is opened for; also scopes the write lock. */
  projectId: string;
  /** The committed base project the session opens on, as a structured `WireCodec` value. */
  base: unknown;
  /** The base version id the workspace starts at. */
  baseVersion: string;
}

/** Opens a workspace session over the transpiled engine and serves its sync-loop verbs, mutations under the write lock. */
export function startWorkspaceSessionWorker(options: WorkspaceSessionWorkerOptions): void {
  const session = openWorkspaceSession(options.bundle, options.projectId, options.base, options.baseVersion);
  serveEngine(options.endpoint, createWorkspaceSessionEngine(session), {
    mutatingMethods: WORKSPACE_SESSION_MUTATING_METHODS,
    workspaceId: options.projectId,
  });
}

/**
 * The Web Worker bootstrap for the **store-backed workspace host** (ADR 0015 phase 2.7): serves the high-level SDK verbs
 * (`open` / `record` / `update` / `commit` / …) of a {@link WorkspaceHost} that drives the async `WorkspaceStore`,
 * `PendingLogStore`, and server transport around the synchronous transpiled session — the offline-first client's full
 * loop in the worker. The caller constructs the host with the browser stores (`IndexedDbWorkspaceStore`,
 * `OpfsPendingLogStore`) and the `RepositoryEndpoint` before starting the worker.
 */
export interface WorkspaceHostWorkerOptions {
  /** The message channel to the main thread. */
  endpoint: MessageEndpoint;
  /** The store-backed host (already constructed with its bundle, stores, transport, and project id). */
  host: WorkspaceHost;
  /**
   * The **workspace** id that scopes the write lock — a (project, branch) slot, not a bare project id. Two branches
   * of one project are two workspaces that must serialize independently; naming this `projectId` is what previously
   * led callers to hand it one, so that a second branch was refused as single-writer contention with itself.
   */
  workspaceId: string;
}

/** Serves a store-backed {@link WorkspaceHost}'s SDK verbs over the worker endpoint, mutations under the write lock. */
export function startWorkspaceHostWorker(options: WorkspaceHostWorkerOptions): void {
  serveEngine(options.endpoint, createWorkspaceHostEngine(options.host), {
    mutatingMethods: WORKSPACE_HOST_MUTATING_METHODS,
    workspaceId: options.workspaceId,
  });
}
