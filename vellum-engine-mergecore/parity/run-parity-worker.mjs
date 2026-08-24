/**
 * Worker-runtime parity harness (ADR 0015 phase 2.7 + 2.8): proves the J2CL-transpiled merge engine runs **behind the
 * Web Worker RPC boundary and under the per-workspace write lock**, not just as a direct function call. It loads the
 * real transpiled bundle (see `load-bundle.mjs`), builds the `EngineHost` adapter, serves it over an in-memory message
 * channel with the write lock — exactly as `vellum-client-web/src/runtime` does in the browser — and replays every
 * golden fixture through `WorkspaceClient.call("merge", …)`, asserting exact agreement with the Java goldens and that
 * every merge ran while holding the workspace write lock.
 *
 * The loopback / host / client / lock / adapter code below MIRRORS `vellum-client-web/src/runtime/{protocol,host,
 * client,locks,engine}.ts` (which the client-web vitest suite exercises for real, with a faithful fake bundle). Mirroring
 * — rather than importing — keeps this harness runnable from a fresh checkout with no TypeScript build (`dist/` is
 * git-ignored), the same trade the parity comparison logic makes in `run-parity.mjs`.
 *
 *   node vellum-engine-mergecore/parity/run-parity-worker.mjs
 */
import { loadMergeCoreBundle, loadFixtures } from "./load-bundle.mjs";

// ---- mirror of src/runtime/protocol.ts (loopback channel) ----------------------------------------------------------
function loopback() {
  const left = { onmessage: null, postMessage: (m) => queueMicrotask(() => right.onmessage?.({ data: m })) };
  const right = { onmessage: null, postMessage: (m) => queueMicrotask(() => left.onmessage?.({ data: m })) };
  return [left, right];
}

// ---- mirror of src/runtime/locks.ts (workspace write lock) ---------------------------------------------------------
function workspaceWriteLockName(workspaceId) {
  return `vellum:writer:${workspaceId}`;
}
/** Serializes callbacks per lock name (the property a real Web Lock provides) and logs acquire/release. */
class SerializingLocks {
  log = [];
  #tail = new Map();
  request(name, _options, callback) {
    const prior = this.#tail.get(name) ?? Promise.resolve();
    const run = prior.then(async () => {
      this.log.push(`acquire:${name}`);
      try {
        return await callback();
      } finally {
        this.log.push(`release:${name}`);
      }
    });
    this.#tail.set(name, run.then(() => undefined, () => undefined));
    return run;
  }
}
async function withWorkspaceWriteLock(workspaceId, fn, locks) {
  if (!locks) return fn();
  return locks.request(workspaceWriteLockName(workspaceId), { mode: "exclusive" }, fn);
}

// ---- mirror of src/runtime/host.ts (worker message loop) -----------------------------------------------------------
function serveEngine(endpoint, engine, options = {}) {
  const mutating = new Set(options.mutatingMethods ?? []);
  const workspaceId = options.workspaceId ?? "default";
  endpoint.onmessage = async (event) => {
    const request = event.data;
    if (!request || typeof request.id !== "number" || typeof request.method !== "string") return;
    try {
      const handler = engine[request.method];
      if (typeof handler !== "function") throw new Error(`unknown engine method: ${request.method}`);
      const invoke = () => Promise.resolve(handler.apply(engine, request.args ?? []));
      const result = mutating.has(request.method)
        ? await withWorkspaceWriteLock(workspaceId, invoke, options.locks)
        : await invoke();
      endpoint.postMessage({ id: request.id, ok: true, result });
    } catch (error) {
      const e = error instanceof Error ? error : new Error(String(error));
      endpoint.postMessage({ id: request.id, ok: false, error: { name: e.name || "Error", message: e.message } });
    }
  };
}

// ---- mirror of src/runtime/client.ts (main-thread proxy) -----------------------------------------------------------
class WorkspaceClient {
  #sequence = 0;
  #pending = new Map();
  constructor(endpoint) {
    this.endpoint = endpoint;
    endpoint.onmessage = (event) => this.#receive(event.data);
  }
  call(method, ...args) {
    const id = ++this.#sequence;
    return new Promise((resolve, reject) => {
      this.#pending.set(id, { resolve, reject });
      this.endpoint.postMessage({ id, method, args });
    });
  }
  #receive(response) {
    if (!response || typeof response.id !== "number") return;
    const waiter = this.#pending.get(response.id);
    if (!waiter) return;
    this.#pending.delete(response.id);
    if (response.ok) waiter.resolve(response.result);
    else {
      const error = new Error(response.error.message);
      error.name = response.error.name;
      waiter.reject(error);
    }
  }
}

// ---- mirror of src/runtime/engine.ts (the transpiled-bundle adapter) -----------------------------------------------
const MERGE_CORE_MUTATING_METHODS = ["merge"];
function createMergeCoreEngine(bundle) {
  return {
    merge: (request) =>
      JSON.parse(
        bundle.mergeJson(
          JSON.stringify(request.base),
          JSON.stringify(request.local),
          JSON.stringify(request.incoming),
          request.policy,
        ),
      ),
    maxSeverity: (a, b) => bundle.maxSeverity(String(a), String(b)),
  };
}

// ---- the gate: real transpiled engine, driven through the worker RPC + write lock ----------------------------------
function jsonEqual(a, b) {
  if (a === b) return true;
  if (a === null || b === null || typeof a !== typeof b) return false;
  if (Array.isArray(a) || Array.isArray(b)) {
    if (!Array.isArray(a) || !Array.isArray(b) || a.length !== b.length) return false;
    return a.every((item, i) => jsonEqual(item, b[i]));
  }
  if (typeof a === "object") {
    const keys = Object.keys(a);
    if (keys.length !== Object.keys(b).length) return false;
    return keys.every((k) => Object.prototype.hasOwnProperty.call(b, k) && jsonEqual(a[k], b[k]));
  }
  return false;
}

const bundle = loadMergeCoreBundle();
const fixtures = loadFixtures();

const locks = new SerializingLocks();
const [main, worker] = loopback();
serveEngine(worker, createMergeCoreEngine(bundle), {
  mutatingMethods: MERGE_CORE_MUTATING_METHODS,
  workspaceId: "parity",
  locks,
});
const client = new WorkspaceClient(main);

let failures = 0;
for (const fixture of fixtures) {
  const output = await client.call("merge", {
    base: fixture.base,
    local: fixture.local,
    incoming: fixture.incoming,
    policy: fixture.policy,
  });
  const mismatches = [];
  if (output.status !== fixture.expected.status) mismatches.push("status");
  if (output.decisionCount !== fixture.expected.decisionCount) mismatches.push("decisionCount");
  if (!jsonEqual(output.mergedProject, fixture.expected.mergedProject)) mismatches.push("mergedProject");
  if (!jsonEqual(output.mergedPending, fixture.expected.mergedPending)) mismatches.push("mergedPending");
  const ok = mismatches.length === 0;
  if (!ok) failures++;
  console.log(`${ok ? "PASS" : "FAIL"}  ${fixture.name}${ok ? "" : "  (" + mismatches.join(", ") + ")"}`);
}

// Every merge is a mutating verb, so each must have acquired+released the workspace write lock exactly once.
const acquires = locks.log.filter((e) => e === "acquire:vellum:writer:parity").length;
const lockOk = acquires === fixtures.length;
console.log(
  `\nwrite lock: ${acquires}/${fixtures.length} merges ran under vellum:writer:parity ${lockOk ? "✓" : "✗"}`,
);

if (failures === 0 && lockOk) {
  console.log(
    `merge parity gate (worker runtime): ${fixtures.length}/${fixtures.length} fixtures agree with the Java goldens, ` +
      "each merged behind the RPC boundary under the write lock ✓",
  );
} else {
  console.error(`\ngate failed: ${failures} fixture mismatch(es)${lockOk ? "" : ", write-lock count wrong"}`);
  process.exit(1);
}
