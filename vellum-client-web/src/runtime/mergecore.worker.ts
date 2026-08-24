import { runMergeCoreWorker, defaultWorkerEnv, type WorkerScope } from "./mergecore-worker.js";

/**
 * The Web Worker entry module for the offline-first engine (ADR 0015 phase 2.7) — the target of
 * `new Worker(new URL('./mergecore.worker.js', import.meta.url), { type: 'classic' })`. It runs the transpiled engine
 * with the real browser stores (IndexedDB snapshots, an OPFS pending log) and a `fetch` server transport, and serves
 * the workspace SDK verbs over the main↔worker RPC. All the logic lives in `mergecore-worker.ts`; this file is only the
 * executable shim that binds it to the worker global scope. The main thread drives it with `connectMergeCoreWorker`.
 */
const scope = self as unknown as WorkerScope;
runMergeCoreWorker(scope, defaultWorkerEnv(scope));
