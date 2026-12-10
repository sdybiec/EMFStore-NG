/**
 * Session-runtime parity harness (ADR 0015 phase 2.7): proves the **broadened sync-loop verbs** of the transpiled
 * engine — the stateful `WorkspaceSession` (`ProjectSpace` + `Merger` local edit → reconcile loop) — run behind the Web
 * Worker RPC boundary under the per-workspace write lock, and reproduce the merge-parity goldens through the
 * record → applyIncoming path (not the one-shot `mergeJson`). For each golden fixture it opens a session on the base
 * project, records the fixture's local edits, applies its incoming span, and asserts the returned merge result equals
 * the golden — plus that the session rebased correctly (base advances on MERGED, stays put on ABORTED).
 *
 * The loopback / host / client / lock code mirrors `vellum-client-web/src/runtime` (exercised for real by the
 * client-web vitest suite over a faithful fake session); mirroring keeps this runnable from a fresh checkout with no TS
 * build, the same trade `run-parity.mjs` / `run-parity-worker.mjs` make.
 *
 *   node vellum-engine-mergecore/parity/run-parity-session.mjs
 */
import { loadMergeCoreBundle, loadFixtures } from "./load-bundle.mjs";

// ---- mirror of src/runtime/{protocol,locks,host,client}.ts ---------------------------------------------------------
function loopback() {
  const left = { onmessage: null, postMessage: (m) => queueMicrotask(() => right.onmessage?.({ data: m })) };
  const right = { onmessage: null, postMessage: (m) => queueMicrotask(() => left.onmessage?.({ data: m })) };
  return [left, right];
}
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
function serveEngine(endpoint, engine, options = {}) {
  const mutating = new Set(options.mutatingMethods ?? []);
  const workspaceId = options.workspaceId ?? "default";
  const locks = options.locks;
  endpoint.onmessage = async (event) => {
    const request = event.data;
    if (!request || typeof request.id !== "number" || typeof request.method !== "string") return;
    try {
      const handler = engine[request.method];
      if (typeof handler !== "function") throw new Error(`unknown engine method: ${request.method}`);
      const invoke = () => Promise.resolve(handler.apply(engine, request.args ?? []));
      const result =
        mutating.has(request.method) && locks
          ? await locks.request(`vellum:writer:${workspaceId}`, { mode: "exclusive" }, invoke)
          : await invoke();
      endpoint.postMessage({ id: request.id, ok: true, result });
    } catch (error) {
      const e = error instanceof Error ? error : new Error(String(error));
      endpoint.postMessage({ id: request.id, ok: false, error: { name: e.name || "Error", message: e.message } });
    }
  };
}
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

// ---- mirror of src/runtime/engine.ts (the session adapter) ---------------------------------------------------------
const WORKSPACE_SESSION_MUTATING_METHODS = ["recordAll", "applyIncoming", "revert"];
function createWorkspaceSessionEngine(session) {
  return {
    recordAll: (ops) => session.recordAll(JSON.stringify(ops)),
    applyIncoming: (incoming, policy, headVersion) =>
      JSON.parse(session.applyIncoming(JSON.stringify(incoming), String(policy), String(headVersion))),
    project: () => JSON.parse(session.project()),
    pending: () => JSON.parse(session.pending()),
    baseVersion: () => session.baseVersion(),
    hasPending: () => session.hasPending(),
    revert: () => session.revert(),
  };
}

// ---- the gate: real transpiled session, per fixture, through the RPC + write lock ----------------------------------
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

let failures = 0;
let totalMutationLocks = 0;
for (const fixture of fixtures) {
  const locks = new SerializingLocks();
  const session = bundle.openSession(JSON.stringify(fixture.base), "parity", "v0");
  const [main, worker] = loopback();
  serveEngine(worker, createWorkspaceSessionEngine(session), {
    mutatingMethods: WORKSPACE_SESSION_MUTATING_METHODS,
    workspaceId: "parity",
    locks,
  });
  const client = new WorkspaceClient(main);

  // The offline edit → reconcile loop, all across the RPC boundary.
  await client.call("recordAll", fixture.local);
  const output = await client.call("applyIncoming", fixture.incoming, fixture.policy, "v1");
  const baseAfter = await client.call("baseVersion");

  const mismatches = [];
  if (output.status !== fixture.expected.status) mismatches.push("status");
  if (output.decisionCount !== fixture.expected.decisionCount) mismatches.push("decisionCount");
  if (!jsonEqual(output.mergedProject, fixture.expected.mergedProject)) mismatches.push("mergedProject");
  if (!jsonEqual(output.mergedPending, fixture.expected.mergedPending)) mismatches.push("mergedPending");
  const expectVersion = fixture.expected.status === "MERGED" ? "v1" : "v0";
  if (baseAfter !== expectVersion) mismatches.push(`baseVersion(${baseAfter}≠${expectVersion})`);

  const ok = mismatches.length === 0;
  if (!ok) failures++;
  // recordAll + applyIncoming = two mutating calls per fixture, each under the lock.
  totalMutationLocks += locks.log.filter((e) => e === "acquire:vellum:writer:parity").length;
  console.log(`${ok ? "PASS" : "FAIL"}  ${fixture.name}${ok ? "" : "  (" + mismatches.join(", ") + ")"}`);
}

// The host asks the engine to leave the whole project out of its replies (update() returns it only on request). That
// must change nothing else: the same fixtures, on a session told to omit it, give no mergedProject, the golden
// pending batch, and the golden project from project() — read directly, so the omission is the engine's, not a
// host dropping the field.
let omitFailures = 0;
for (const fixture of fixtures) {
  const lean = bundle.openSession(JSON.stringify(fixture.base), "parity-lean", "v0");
  lean.omitProjectFromReplies();
  lean.recordAll(JSON.stringify(fixture.local));
  const reply = JSON.parse(lean.applyIncoming(JSON.stringify(fixture.incoming), fixture.policy, "v1"));
  const wrong = [];
  if ("mergedProject" in reply) wrong.push("mergedProject present");
  if (reply.status !== fixture.expected.status) wrong.push("status");
  if (!jsonEqual(reply.mergedPending, fixture.expected.mergedPending)) wrong.push("mergedPending");
  if (!jsonEqual(JSON.parse(lean.project()), fixture.expected.mergedProject)) wrong.push("project()");
  if (wrong.length > 0) {
    omitFailures++;
    console.log(`FAIL  ${fixture.name} with the project omitted  (${wrong.join(", ")})`);
  }
}
console.log(`project omitted: ${fixtures.length - omitFailures}/${fixtures.length} fixtures unchanged ${omitFailures === 0 ? "✓" : "✗"}`);
failures += omitFailures;

const expectedLocks = fixtures.length * 2; // recordAll + applyIncoming per fixture
const lockOk = totalMutationLocks === expectedLocks;
console.log(`\nwrite lock: ${totalMutationLocks}/${expectedLocks} session mutations ran under vellum:writer:parity ${lockOk ? "✓" : "✗"}`);

if (failures === 0 && lockOk) {
  console.log(
    `session parity gate (worker runtime): ${fixtures.length}/${fixtures.length} fixtures reproduced through the ` +
      "record → applyIncoming sync loop, each mutation behind the RPC boundary under the write lock ✓",
  );
} else {
  console.error(`\ngate failed: ${failures} fixture mismatch(es)${lockOk ? "" : ", write-lock count wrong"}`);
  process.exit(1);
}
