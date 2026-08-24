import { serveEngine } from "./host.js";
import type { MessageEndpoint } from "./protocol.js";
import {
  createMergeCoreEngine,
  MERGE_CORE_MUTATING_METHODS,
  type MergeCoreBundle,
} from "./engine.js";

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
