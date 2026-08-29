import { IndexedDbWorkspaceStore } from "../workspace/indexeddb.js";
import { OpfsPendingLogStore } from "../pending/opfs.js";
import { VellumTransport } from "../transport.js";
import { RepositoryEndpoint } from "../endpoint.js";
import type { WorkspaceStore } from "../workspace/store.js";
import type { PendingLogStore } from "../pending/store.js";
import { WorkspaceClient } from "./client.js";
import { endpointFromWorker, type WorkerLike } from "./protocol.js";
import { resolveMergeCoreBundle, type GoogRuntime, type MergeCoreBundle } from "./engine.js";
import { WorkspaceHost, type SyncEndpoint } from "./workspace-host.js";
import { WorkspaceBusyError } from "../errors.js";
import { startWorkspaceHostWorker } from "./worker.js";
import { DEFAULT_BRANCH, branchSlot } from "../branches.js";

/**
 * The real Web Worker entry for the offline-first engine (ADR 0015 phase 2.7): it stands up the transpiled engine with
 * the **real browser stores** — `IndexedDbWorkspaceStore` (base-state snapshots), `OpfsPendingLogStore` (the durable
 * edit log, on an OPFS sync handle only reachable inside a worker), and a `RepositoryEndpoint` over `fetch` — behind a
 * {@link WorkspaceHost}, and serves its SDK verbs over the main↔worker RPC. The orchestration is injectable
 * ({@link MergeCoreWorkerEnv}) so it is unit-tested with in-memory fakes; {@link defaultWorkerEnv} supplies the real
 * implementations from a worker global scope.
 *
 * <p>The actual worker module (`mergecore.worker.ts`) is two lines: `runMergeCoreWorker(self, defaultWorkerEnv(self))`.
 * The main thread connects with {@link connectMergeCoreWorker}, which drives the init handshake and returns a
 * {@link WorkspaceClient} once the worker's stores are open.
 */

/** The narrow worker global-scope surface this entry uses (a `DedicatedWorkerGlobalScope`, typed structurally). */
export interface WorkerScope extends WorkerLike {
  importScripts(...urls: string[]): void;
  goog?: GoogRuntime;
  [key: string]: unknown;
}

/** Configuration the main thread sends to open a workspace in the worker. */
export interface MergeCoreWorkerConfig {
  /** URLs of the transpiled goog bundles, in load order (bootstrap, JRE, app) — `importScripts`'d in the worker. */
  bundleScripts: string[];
  /** The project whose workspace this worker drives; with `branch`, scopes the write lock and store names. */
  projectId: string;
  /** Absolute base URL of the Vellum server. */
  baseUrl: string;
  /** The authenticated session id to carry on requests, or null/absent for an unauthenticated (read-only) endpoint. */
  sessionId?: string | null;
  /** Defaults to {@link DEFAULT_BRANCH}. */
  branch?: string;
  /** Commit-log author identity; defaults to `"browser"`. */
  author?: string;
  /** IndexedDB database name; defaults to `"vellum-workspace"`. */
  dbName?: string;
  /** OPFS pending-log name; defaults to `vellum-pending-{slot}`, the slot being branch-aware. */
  logName?: string;
}

/** The injectable environment: how the worker loads the bundle, opens its stores, and reaches the server. */
export interface MergeCoreWorkerEnv {
  /** Loads the transpiled bundle scripts (real: `importScripts`; a no-op where the bundle is already present). */
  importBundle(urls: string[]): void;
  /** Resolves the loaded `vellum.MergeCoreBundle`. */
  resolveBundle(): MergeCoreBundle;
  /** Opens the base-state snapshot store. */
  openWorkspaceStore(dbName: string): Promise<WorkspaceStore>;
  /** Opens the durable pending-op log. */
  openPendingLog(name: string): Promise<PendingLogStore>;
  /** Builds the server transport for the sync loop. */
  makeEndpoint(baseUrl: string, sessionId: string | null): SyncEndpoint;
}

/**
 * Opens the workspace's stores and serves a {@link WorkspaceHost} over `messageEndpoint`. Called once per worker, after
 * the main thread's init message. Returns the host (for tests); the running SPA reaches it through the RPC channel.
 */
export async function bootMergeCoreWorker(
  config: MergeCoreWorkerConfig,
  env: MergeCoreWorkerEnv,
  messageEndpoint: WorkerLike,
): Promise<WorkspaceHost> {
  env.importBundle(config.bundleScripts);
  const bundle = env.resolveBundle();
  // A workspace is a (project, branch) pair, not a project. All three names below are per-workspace for that reason:
  // the durable pending log, the snapshot slot, and the write lock. Keying any of them by project id alone makes two
  // branches of one project collide in the browser's real stores, and the collision is silent — `checkout` recovers
  // an existing snapshot, so the second branch adopts the first's state and reports the branch you asked for while
  // holding the other one's work. `branchSlot` leaves the default branch on the bare project id, so nothing already
  // stored has to migrate.
  const slot = branchSlot(config.projectId, config.branch ?? DEFAULT_BRANCH);
  const [store, pendingLog] = await Promise.all([
    env.openWorkspaceStore(config.dbName ?? "vellum-workspace"),
    env.openPendingLog(config.logName ?? `vellum-pending-${slot}`),
  ]);
  const endpoint = env.makeEndpoint(config.baseUrl, config.sessionId ?? null);
  const host = new WorkspaceHost({
    bundle,
    store,
    pendingLog,
    endpoint,
    projectId: config.projectId,
    slot,
    ...(config.branch !== undefined ? { branch: config.branch } : {}),
    ...(config.author !== undefined ? { author: config.author } : {}),
  });
  startWorkspaceHostWorker({ endpoint: endpointFromWorker(messageEndpoint), host, workspaceId: slot });
  return host;
}

/** The message the main thread sends to open a workspace, and the ack the worker posts once its stores are ready. */
interface InitMessage {
  type: "init";
  config: MergeCoreWorkerConfig;
}

/**
 * Drives the worker side of the init handshake: on the main thread's `{type:'init', config}` it boots the host (opening
 * the real stores) and posts `{type:'ready'}`. RPC messages that arrive after `ready` flow to the served host; the
 * `init` message is ignored by the RPC endpoint (it carries no request id), so the two share one channel cleanly.
 */
export function runMergeCoreWorker(scope: WorkerScope, env: MergeCoreWorkerEnv): void {
  scope.addEventListener("message", (event) => {
    const message = event.data as Partial<InitMessage> | null;
    if (message && message.type === "init" && message.config) {
      void bootMergeCoreWorker(message.config, env, scope).then(
        () => scope.postMessage({ type: "ready" }),
        (error: unknown) =>
          scope.postMessage({
            type: "error",
            message: error instanceof Error ? error.message : String(error),
            // Preserve the error *kind* across the boundary (Error objects can't travel) so the main thread can rebuild
            // a typed error — notably WorkspaceBusyError for the single-writer OPFS-handle contention.
            name: error instanceof Error ? error.name : undefined,
          }),
      );
    }
  });
}

/**
 * The real worker environment from a worker global scope: `importScripts` for the bundle, `resolveMergeCoreBundle` off
 * `scope.goog`, the real `IndexedDbWorkspaceStore` / `OpfsPendingLogStore`, and a `RepositoryEndpoint` over a
 * session-scoped `VellumTransport`.
 */
export function defaultWorkerEnv(scope: WorkerScope): MergeCoreWorkerEnv {
  return {
    importBundle: (urls) => {
      // Configure Closure's uncompiled bootstrap before the goog bundles run: an identity eval-prefilter (the bootstrap
      // evals its bundled modules through `CLOSURE_EVAL_PREFILTER`), no debug loader / dep-fetch (there is no network
      // deps file in a worker). These must be set on the worker global before `importScripts`.
      scope["CLOSURE_EVAL_PREFILTER"] = (src: string) => src;
      scope["CLOSURE_NO_DEPS"] = true;
      scope["CLOSURE_UNCOMPILED_DEFINES"] = { "goog.ENABLE_DEBUG_LOADER": false };
      scope.importScripts(...urls);
    },
    resolveBundle: () => {
      if (!scope.goog) throw new Error("goog runtime not present after importScripts — check the bundle scripts");
      return resolveMergeCoreBundle(scope.goog);
    },
    openWorkspaceStore: (dbName) => IndexedDbWorkspaceStore.open(dbName),
    openPendingLog: (name) => OpfsPendingLogStore.open(name),
    makeEndpoint: (baseUrl, sessionId) => {
      const transport = new VellumTransport({ baseUrl });
      transport.setSession(sessionId);
      return new RepositoryEndpoint(transport);
    },
  };
}

/**
 * The main-thread counterpart: sends the init config to `worker`, waits for its `ready` ack (the stores are open), and
 * resolves with a {@link WorkspaceClient} bound to the worker. Rejects if the worker reports an init error.
 */
export function connectMergeCoreWorker(worker: WorkerLike, config: MergeCoreWorkerConfig): Promise<WorkspaceClient> {
  return new Promise((resolve, reject) => {
    let settled = false;
    worker.addEventListener("message", (event) => {
      if (settled) return;
      const message = event.data as { type?: string; message?: string; name?: string } | null;
      if (message?.type === "ready") {
        settled = true;
        resolve(new WorkspaceClient(endpointFromWorker(worker)));
      } else if (message?.type === "error") {
        settled = true;
        // Re-raise the single-writer contention as its typed error so callers can branch on it (e.g. open read-only in
        // the second tab); everything else stays a generic startup failure.
        if (message.name === "WorkspaceBusyError") {
          reject(new WorkspaceBusyError(message.message ?? "workspace already open in another tab"));
        } else {
          reject(new Error(`merge-core worker failed to start: ${message.message ?? "unknown error"}`));
        }
      }
    });
    worker.postMessage({ type: "init", config } satisfies InitMessage);
  });
}
