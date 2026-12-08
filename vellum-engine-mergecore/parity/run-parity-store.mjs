/**
 * Store-loop parity harness (ADR 0015 phase 2.7): proves the **async stores driven around the synchronous engine**
 * carry the real transpiled sync loop end to end. For each golden fixture it runs the offline-first client loop —
 * open (persist base snapshot) → record local edits (durable pending log) → update (fetch the incoming span from a
 * fake endpoint, reconcile in the session, flush the new base snapshot + rebased log) — over an in-memory
 * `WorkspaceStore` + `PendingLogStore`, asserting the reconciled result equals the golden. It then **reopens a fresh
 * host over the same durable stores** (a crash / reload) and asserts the recovered working state matches — the
 * `recover(baseSnapshot, pendingLog)` contract, with the real engine.
 *
 * The store/log/orchestrator code mirrors `vellum-client-web/src/{workspace,pending}/store.ts` and
 * `src/runtime/workspace-host.ts` (exercised for real by the client-web vitest suite over a faithful fake engine);
 * mirroring keeps this runnable from a fresh checkout with no TS build.
 *
 *   node vellum-engine-mergecore/parity/run-parity-store.mjs
 */
import { loadMergeCoreBundle, loadFixtures } from "./load-bundle.mjs";

const enc = new TextEncoder();
const dec = new TextDecoder();

// ---- mirror of the in-memory WorkspaceStore + PendingLogStore ------------------------------------------------------
function memWorkspaceStore() {
  const snapshots = new Map();
  return {
    projectSlot: (id) => id,
    async readSnapshot(slot) {
      return snapshots.has(slot) ? snapshots.get(slot).slice() : null;
    },
    async writeSnapshot(slot, bytes) {
      snapshots.set(slot, bytes.slice());
    },
    async deleteProject(slot) {
      snapshots.delete(slot);
    },
  };
}
function memPendingLog() {
  let records = [];
  let header = null;
  return {
    append: (bytes) => records.push(bytes.slice()),
    readAll: () => records.map((r) => r.slice()),
    clear: () => (records = []),
    writeHeader: (h) => (header = { ...h }),
    readHeader: () => (header ? { ...header } : null),
    replace: (rs, h) => {
      records = rs.map((r) => r.slice());
      header = h ? { ...h } : null;
    },
  };
}

// ---- mirror of WorkspaceHost (open / record / update / flush) -------------------------------------------------------
function workspaceHost({ bundle, store, pendingLog, endpoint, projectId }) {
  const slot = store.projectSlot(projectId);
  let session = null;
  const header = (baseVersion) => ({ projectId, baseVersion, commitToken: null });
  // The real host's flush: stage the snapshot under its version, replace the log (the commit point), promote.
  const staged = `${slot}#staged`;
  async function flush(baseVersion) {
    const baseProject = session.baseProject();
    await store.writeSnapshot(staged, enc.encode(JSON.stringify({ version: baseVersion, project: baseProject })));
    pendingLog.replace(JSON.parse(session.pending()).map((op) => enc.encode(JSON.stringify(op))), header(baseVersion));
    await store.writeSnapshot(slot, enc.encode(baseProject));
    await store.deleteProject(staged);
  }
  async function recoveredSnapshot() {
    const stagedBytes = await store.readSnapshot(staged);
    if (stagedBytes) {
      const { version, project } = JSON.parse(dec.decode(stagedBytes));
      if (pendingLog.readHeader()?.baseVersion === version) await store.writeSnapshot(slot, enc.encode(project));
      await store.deleteProject(staged);
    }
    return store.readSnapshot(slot);
  }
  return {
    async open(initialBase, initialVersion = "v0") {
      const snapshot = await recoveredSnapshot();
      if (snapshot) {
        const h = pendingLog.readHeader();
        session = bundle.openSession(dec.decode(snapshot), projectId, h?.baseVersion ?? initialVersion);
        const records = pendingLog.readAll();
        if (records.length) session.recordAll(JSON.stringify(records.map((r) => JSON.parse(dec.decode(r)))));
      } else {
        session = bundle.openSession(JSON.stringify(initialBase), projectId, initialVersion);
        await store.writeSnapshot(slot, enc.encode(JSON.stringify(initialBase)));
        pendingLog.writeHeader(header(initialVersion));
      }
    },
    async record(ops) {
      session.recordAll(JSON.stringify(ops));
      for (const op of ops) pendingLog.append(enc.encode(JSON.stringify(op)));
      pendingLog.writeHeader(header(session.baseVersion()));
    },
    async update(policy) {
      const base = session.baseVersion();
      const head = await endpoint.headOf();
      if (head === base) return { status: "UP_TO_DATE", version: base };
      const incoming = await endpoint.getChanges();
      const out = JSON.parse(session.applyIncoming(JSON.stringify(incoming), policy, head));
      if (out.status === "MERGED") await flush(head);
      return { version: head, ...out };
    },
    async commit(message) {
      const base = session.baseVersion();
      if (!session.hasPending()) return { status: "NOTHING_TO_COMMIT", version: base };
      const cp = JSON.parse(session.changePackageJson("browser", message));
      const receipt = await endpoint.commit(base, cp, cp.logMessage);
      session.markCommitted(receipt.version);
      await flush(receipt.version);
      return { status: "COMMITTED", version: receipt.version };
    },
    project: () => JSON.parse(session.project()),
    pending: () => JSON.parse(session.pending()),
    baseVersion: () => session.baseVersion(),
    hasPending: () => session.hasPending(),
  };
}

function jsonEqual(a, b) {
  return JSON.stringify(a) === JSON.stringify(b); // WireCodec output is deterministically ordered
}

const bundle = loadMergeCoreBundle();
const fixtures = loadFixtures();

let failures = 0;
// RETRY-POLICY: not a retry loop — one golden fixture per iteration against a fake endpoint that always accepts.
// Nothing is re-attempted, and there is no second client to be refused by.
for (const fx of fixtures) {
  const store = memWorkspaceStore();
  const log = memPendingLog();
  let committed = null;
  const endpoint = {
    headOf: async () => "v1",
    getChanges: async () => fx.incoming,
    commit: async (expectedBase, changePackage, logField) => {
      committed = { expectedBase, changePackage, logField };
      return { version: "v2", branch: "main", sequence: 1 };
    },
  };

  const host = workspaceHost({ bundle, store, pendingLog: log, endpoint, projectId: "parity" });
  await host.open(fx.base, "v0");
  await host.record(fx.local);
  const out = await host.update(fx.policy);

  const mismatches = [];
  if (out.status !== fx.expected.status) mismatches.push("status");
  if (out.decisionCount !== fx.expected.decisionCount) mismatches.push("decisionCount");
  if (!jsonEqual(out.mergedProject, fx.expected.mergedProject)) mismatches.push("mergedProject");
  if (!jsonEqual(out.mergedPending, fx.expected.mergedPending)) mismatches.push("mergedPending");

  // Crash recovery: a fresh host over the SAME durable stores must reconstruct the working state.
  const working = host.project();
  const reopened = workspaceHost({ bundle, store, pendingLog: log, endpoint, projectId: "parity" });
  await reopened.open();
  if (!jsonEqual(reopened.project(), working)) mismatches.push("reopen≠working");

  // Commit send-half: the real engine builds the WireCodec envelope; verify its shape + post-commit state.
  const hadPending = host.hasPending();
  const baseBefore = host.baseVersion();
  const cr = await host.commit("sync");
  if (hadPending) {
    const cp = committed?.changePackage;
    const okEnvelope =
      cp && Array.isArray(cp.operations) &&
      cp.logMessage && cp.logMessage.author === "browser" && cp.logMessage.timestamp === null &&
      cp.logMessage.message === "sync" &&
      jsonEqual(committed.logField, cp.logMessage) && committed.expectedBase === baseBefore;
    if (!okEnvelope) mismatches.push("changePackageEnvelope");
    if (cr.status !== "COMMITTED" || host.hasPending() || host.baseVersion() !== "v2") mismatches.push("postCommitState");
  }

  const ok = mismatches.length === 0;
  if (!ok) failures++;
  console.log(`${ok ? "PASS" : "FAIL"}  ${fx.name}${ok ? "" : "  (" + mismatches.join(", ") + ")"}`);
}

if (failures === 0) {
  console.log(
    `\nstore-loop parity gate: ${fixtures.length}/${fixtures.length} fixtures ran the open → record → update loop over ` +
      "the async stores, reconciled to the goldens, and reopened to the same working state ✓",
  );
} else {
  console.error(`\ngate failed: ${failures} fixture mismatch(es)`);
  process.exit(1);
}
