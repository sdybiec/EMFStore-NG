import type { EngineHost } from "./host.js";
import type { MergeRequest, MergeOutput, MergeEngineUnderTest } from "../parity/runner.js";

/**
 * The adapter from the **J2CL-transpiled merge core** (`vellum-engine-mergecore`, ADR 0015 phase 2.6) to the Web Worker
 * runtime's {@link EngineHost} (phase 2.7). The transpiled bundle exposes a small `@JsType` surface under the global
 * `vellum` namespace — the same `Merger` / `WireCodec` the desktop and CLI run, now in JavaScript — and this module
 * turns it into the by-name method table the worker host dispatches to, marshalling the JSON the engine speaks across
 * the boundary. This is the concrete `EngineHost` referenced by `host.ts`: in the browser it wraps the real transpiled
 * bundle; the runtime's unit tests wrap a faithful fake with the same contract.
 */

/**
 * The JavaScript surface the transpiled `MergeCoreBundle` exposes (its `@JsType(namespace = "vellum")` methods). Both
 * take/return `WireCodec` JSON as strings — the engine owns `Project`/operation serialization, so the boundary is plain
 * text, not structured objects.
 */
export interface MergeCoreBundle {
  /**
   * Replays one merge scenario through the transpiled `Merger`: decode base + local + incoming from their `WireCodec`
   * JSON, apply the local ops, merge under the named policy, and return `{status, decisionCount, mergedProject,
   * mergedPending}` as a JSON string.
   */
  mergeJson(baseJson: string, localJson: string, incomingJson: string, policy: string): string;
  /** The stronger of two conflict-severity names — a pure merge-core primitive. */
  maxSeverity(a: string, b: string): string;
}

/** The minimal Closure runtime surface used to fetch the transpiled module by namespace (`goog.module.get`). */
export interface GoogRuntime {
  module: { get(name: string): unknown };
}

/** The goog-module namespace the transpiled entrypoint registers under. */
export const MERGE_CORE_NAMESPACE = "vellum.MergeCoreBundle";

/** The engine verbs that mutate the workspace and must run under its exclusive write lock (see {@link createMergeCoreEngine}). */
export const MERGE_CORE_MUTATING_METHODS: readonly string[] = ["merge"];

/**
 * Fetches the transpiled `MergeCoreBundle` from a loaded Closure runtime. In a real Web Worker the bundle is brought in
 * with `importScripts('mergecore.js')` (which registers the goog module) and this reads it off `self.goog`; in Node the
 * bundle is evaluated in a `vm` context and this reads it off that context's `goog`. Throws if the module is absent or
 * does not have the expected shape (e.g. the bundle was not loaded first).
 */
export function resolveMergeCoreBundle(goog: GoogRuntime): MergeCoreBundle {
  const bundle = goog.module.get(MERGE_CORE_NAMESPACE) as Partial<MergeCoreBundle> | null | undefined;
  if (!bundle || typeof bundle.mergeJson !== "function" || typeof bundle.maxSeverity !== "function") {
    throw new Error(`transpiled ${MERGE_CORE_NAMESPACE} not found — is the merge-core bundle loaded?`);
  }
  return bundle as MergeCoreBundle;
}

/** Runs one merge through the transpiled engine, marshalling the request to JSON and the reply back to an object. */
export function mergeWith(bundle: MergeCoreBundle, request: MergeRequest): MergeOutput {
  const out = bundle.mergeJson(
    JSON.stringify(request.base),
    JSON.stringify(request.local),
    JSON.stringify(request.incoming),
    request.policy,
  );
  return JSON.parse(out) as MergeOutput;
}

/**
 * Adapts a transpiled bundle to the {@link MergeEngineUnderTest} the merge-parity gate measures — the typed, direct
 * (non-worker) view of the engine. `vellum-engine-mergecore`'s parity harness drives the *same* engine through this.
 */
export function mergeCoreEngineUnderTest(bundle: MergeCoreBundle): MergeEngineUnderTest {
  return { merge: (request) => mergeWith(bundle, request) };
}

/**
 * Builds the worker {@link EngineHost} over a transpiled bundle: the by-name method table `serveEngine` dispatches to.
 * `merge` is classed as **mutating** ({@link MERGE_CORE_MUTATING_METHODS}) — it is the reconciliation step of an update
 * that advances the workspace to the merged state, so it runs under the per-workspace write lock; `maxSeverity` is a
 * pure read. Arguments arrive as the RPC's `unknown[]`, so each verb validates/narrows its own inputs.
 */
export function createMergeCoreEngine(bundle: MergeCoreBundle): EngineHost {
  return {
    merge: (request: unknown): MergeOutput => mergeWith(bundle, request as MergeRequest),
    maxSeverity: (a: unknown, b: unknown): string => bundle.maxSeverity(String(a), String(b)),
  };
}
