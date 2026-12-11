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
import { journalledBase } from "./journal-mirror.mjs";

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
  // The real host's base persistence: a checkpoint and a journal of each sync's operations (journal-mirror.mjs).
  const durable = journalledBase({ bundle, store, pendingLog: pendingLog, slot, projectId, sessionOf: () => session, header });
  return {
    async open(initialBase, initialVersion = "v0") {
      const snapshot = await durable.recovered();
      if (snapshot) {
        const h = pendingLog.readHeader();
        session = await durable.rebuilt(snapshot, h?.baseVersion ?? initialVersion);
        const records = pendingLog.readAll();
        if (records.length) session.recordAll(JSON.stringify(records.map((r) => JSON.parse(dec.decode(r)))));
      } else {
        session = bundle.openSession(JSON.stringify(initialBase), projectId, initialVersion);
        await durable.fresh(initialBase, initialVersion);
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
      if (out.status === "MERGED") await durable.flush(head, incoming);
      return { version: head, ...out };
    },
    async commit(message) {
      const base = session.baseVersion();
      if (!session.hasPending()) return { status: "NOTHING_TO_COMMIT", version: base };
      // As WorkspaceHost.commit does: references left naming what this batch deletes are removed by the engine, as
      // recorded edits, and join the durable log before the commit goes out.
      const scrubs = JSON.parse(session.scrubDeleted());
      if (scrubs.length) {
        for (const op of scrubs) pendingLog.append(enc.encode(JSON.stringify(op)));
        pendingLog.writeHeader(header(base));
      }
      const cp = JSON.parse(session.changePackageJson("browser", message));
      const receipt = await endpoint.commit(base, cp, cp.logMessage);
      session.markCommitted(receipt.version);
      await durable.flush(receipt.version, cp.operations);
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

// An app writes its own operations, and can get an old value wrong: here a put says the key was empty when the base
// holds "seed" for it. The engine derives its base by undoing pending edits, so before record-time correction it lost
// "seed", disagreed with the server's base, and a reopen — which rebuilds the base from the server's operations —
// came back different from the live session (design ledger, 2026-12-10). Recorded as the model holds it, it cannot.
{
  const lib = (entries) => ({ id: "lib", type: "Library", attributes: {}, references: {}, maps: { byElement: entries }, featureMaps: {}, multiAttributes: {} });
  const plain = (id, type) => ({ id, type, attributes: {}, references: {}, maps: {}, featureMaps: {}, multiAttributes: {} });
  const put = (key, oldValue, value) => ({ op: "map", element: "lib", feature: "byElement", key: { k: "ref", v: key }, oldValue, newValue: { dat: { k: "s", v: value } } });
  const base = { elements: [lib([{ key: { k: "ref", v: "b1" }, value: { dat: { k: "s", v: "seed" } } }]), plain("b1", "Book"), plain("author", "Author")] };
  const store = memWorkspaceStore();
  const log = memPendingLog();
  const endpoint = { headOf: async () => "v1", getChanges: async () => [put("author", null, "incoming")] };
  const host = workspaceHost({ bundle, store, pendingLog: log, endpoint, projectId: "app-written" });
  await host.open(base, "v0");
  await host.record([put("b1", null, "local")]); // wrong: b1 held "seed"
  const out = await host.update("PreferLocal");
  const reopened = workspaceHost({ bundle, store, pendingLog: log, endpoint, projectId: "app-written" });
  await reopened.open();
  const ok = out.status === "MERGED" && jsonEqual(reopened.project(), host.project());
  if (!ok) failures++;
  console.log(`${ok ? "PASS" : "FAIL"}  an app-written edit with a wrong old value${ok ? "" : "  (reopen≠working)"}`);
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
