/**
 * the engine-soak tier offline torture harness (design note: docs/design/spa-offline-torture-test-harness.md).
 *
 * The browser analog of the Java harness's Tier A, run in Node: N `WorkspaceHost` actors — each the real browser
 * offline-first loop (open → record → update → commit with rebase) over an in-memory `WorkspaceStore` +
 * `PendingLogStore`, driving the **real J2CL-transpiled merge engine** — sync against **one shared in-memory server**
 * with real optimistic-commit / version semantics. A seeded logical scheduler diverges the actors then contends their
 * commits; a drain loop reconciles everyone to one head; the oracle asserts convergence.
 *
 * <p>The workload layers are cumulative rather than alternative — each adds to the one before, so the interesting
 * question is always what a family collides WITH: ordinary edits across all eleven operation families, then a
 * shared victim pool (delete-vs-reference, double-delete), then mid-edit crashes, then containment — actors
 * building and cascade-deleting containment forests while everything else goes on around them.
 *
 * It is fully deterministic (a seeded PRNG; no `Math.random` / `Date`; fixed element ids; the transpiled engine keeps
 * the Java `LinkedHashMap` iteration order), so a failure reproduces from its seed. This is the shrinkable correctness
 * tier the design note recommends building first — it tortures the *browser host loop and the transpiled engine* over
 * concurrent divergence + rebase, without a browser, OPFS, IndexedDB, or the wire.
 *
 *   node vellum-client-web/torture/engine-soak.mjs            # default seeds + specs
 *   node vellum-client-web/torture/engine-soak.mjs --soak     # gated larger soak
 */
import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { loadMergeCoreBundle } from "../../vellum-engine-mergecore/parity/load-bundle.mjs";
import { assertDeclaredCount } from "../declared-count.mjs";

const enc = new TextEncoder();
const dec = new TextDecoder();

// ---- determinism: a seeded PRNG (mulberry32); never Math.random / Date -----------------------------------------------
function rngFor(seed) {
  let a = seed >>> 0;
  return () => {
    a |= 0;
    a = (a + 0x6d2b79f5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}
const pick = (rng, arr) => arr[Math.floor(rng() * arr.length)];
function shuffle(rng, arr) {
  const a = arr.slice();
  for (let i = a.length - 1; i > 0; i--) {
    const j = Math.floor(rng() * (i + 1));
    [a[i], a[j]] = [a[j], a[i]];
  }
  return a;
}

// ---- the seed model: N elements, each with title (string) + count (int) + a `link` single-ref + `refs` multi-ref;
//      plus, in adversarial mode, a pool of deletable `victim-*` elements that actors both reference and delete -------
function newElement(id) {
  return { id, type: "Node", attributes: { title: { k: "s", v: id }, count: { k: "i", v: 0 } }, references: {}, maps: {}, featureMaps: {}, multiAttributes: {} };
}

/**
 * The genesis model, with **two entries seeded into every indexed feature**.
 *
 * <p>This is the one change the move families needed, and it is a change to the *model* rather than to the
 * generator's probabilities. Every indexed feature used to start empty, so a move intent realized in an early
 * round found a list of length 0 or 1 and emitted nothing — `moveWithin` returns `null` there on purpose. The
 * move families therefore reached the oracles in a handful of late scenarios and were absent from the rest, and
 * raising their roll probability would have papered over that: it would buy more *attempts* at a list that is
 * still too short, not more moves.
 *
 * <p>Seeding is also what makes a move meaningful under contention, which is the only kind of move this tier is
 * for. Two actors can reorder a list that already exists at the shared base; they cannot both reorder a list one
 * of them is still in the middle of creating.
 *
 * <p>References are seeded only between the stable `e*` elements and never to or from a victim: a victim's
 * inbound edges are the adversarial scenarios' subject, and pre-wiring some of them at genesis would mean every
 * such run starts with the delete-scrub case already half-set-up instead of reaching it through concurrent edits.
 */
function genesis(spec) {
  const elements = [];
  for (let i = 0; i < spec.elements; i++) {
    const el = newElement(`e${i}`);
    el.multiAttributes.tags = [{ k: "s", v: `seed-${i}a` }, { k: "s", v: `seed-${i}b` }];
    el.featureMaps.content = [
      { feature: "note", value: { dat: { k: "s", v: `seed-note-${i}a` } } },
      { feature: "note", value: { dat: { k: "s", v: `seed-note-${i}b` } } },
    ];
    elements.push(el);
  }
  if (spec.elements >= 3) {
    for (let i = 0; i < spec.elements; i++) {
      // Two distinct targets, neither the element itself, so `refs` can express a reordering at genesis and stays
      // reference-unique.
      elements[i].references.refs = [`e${(i + 1) % spec.elements}`, `e${(i + 2) % spec.elements}`];
    }
  }
  for (let i = 0; i < (spec.victims ?? 0); i++) elements.push(newElement(`victim-${i}`));
  if (spec.containment) {
    // The shared movable forest, mirroring the Java harness's groves and sprigs. Every sprig starts in `grove-0`
    // so every actor's checkout agrees on where it lives: two actors moving one sprig then record the SAME
    // `oldParent` and differ only in the destination, which is the move-vs-move pair. Neither groves nor sprigs
    // are ever deleted or edited as owners: the shared delete target that owns a containment write is the victim
    // pool's job (see `containmentIntent`), and keeping the two pools apart keeps each one's failures attributable.
    for (let g = 0; g < GROVE_COUNT; g++) elements.push(newElement(`grove-${g}`));
    const firstGrove = elements[elements.length - GROVE_COUNT];
    firstGrove.references[CONTAINMENT_FEATURE] = [];
    for (let s = 0; s < SPRIG_COUNT; s++) {
      elements.push(newElement(`sprig-${s}`));
      firstGrove.references[CONTAINMENT_FEATURE].push(`sprig-${s}`);
    }
  }
  return { elements };
}
const elementIds = (spec) => Array.from({ length: spec.elements }, (_, i) => `e${i}`);
const victimIds = (spec) => Array.from({ length: spec.victims ?? 0 }, (_, i) => `victim-${i}`);
const GROVE_COUNT = 3;
const SPRIG_COUNT = 3;
const groveIds = () => Array.from({ length: GROVE_COUNT }, (_, i) => `grove-${i}`);
const sprigIds = () => Array.from({ length: SPRIG_COUNT }, (_, i) => `sprig-${i}`);

// ---- containment: the one feature this harness treats as ownership, and the walk every consumer of it shares ---------
/**
 * The containment feature, written once.
 *
 * <p>The Java side reaches this through a `ContainmentPolicy` that the generator, the actors' recorders and the
 * oracle all read from one constant, so the workload and the check cannot disagree about what containment *is*.
 * Here the policy is a single feature name and the same rule applies for the same reason: `containmentEdgesOf`
 * below is the only reader, and the workload, the cascade and both invariants all go through it.
 *
 * <p>It is inert everywhere else. No non-containment scenario writes `parts`, so the edge walk finds nothing, the
 * invariants have nothing to check and the delete closure is always `[id]` — which is exactly the
 * `ContainmentPolicy.defaults()` behaviour on the Java side, reached by the same means rather than by a flag.
 */
const CONTAINMENT_FEATURE = "parts";
const isContainmentFeature = (feature) => feature === CONTAINMENT_FEATURE;

/**
 * Every containment edge out of one element, across **all four** structures that can hold one — mirroring
 * `ContainmentEdges.outgoing`.
 *
 * <p>Four, not one, and the count is the whole point of writing this once. An element can hold an id as a plain
 * reference, as a feature-map entry value, as a keyed-map value, or as a keyed-map **key**. That list is the same
 * one {@link referentialIntegrity} above carries a long comment about, having spent its whole life reading three
 * of the four — and the map-key case is the one it could not see, because a key is a tagged value
 * (`{k:"ref", v:"<id>"}`) where a value is a `MapValue` (`{ref:"<id>"}`). A containment walk has exactly the same
 * four paths and exactly the same way to get it wrong, so the shapes are read here in one place.
 *
 * <p>Duplicates are preserved. A child listed twice under one containment feature is two edges, and a consumer
 * counting containers has to see both — that state cannot arise in EMF (adding a contained object again *moves*
 * it) and arrives only from a merge, which is precisely the case this harness produces.
 */
/**
 * `child` and everything beneath it, by the same walk every other consumer uses.
 *
 * <p>Used to keep a generated reparent legal in the state that records it. Moving an element into its own
 * subtree is a cycle one actor could see for itself, and a workload that produced those would turn the soak red
 * on its own generator rather than on the engine. The cycle this fixture exists to reach is the one neither
 * actor can see: two legal moves that only compose into a loop once merged.
 *
 * <p>Guarded against pre-existing cycles rather than assuming there are none — a merged head may already hold
 * one, and that is the state the invariants are there to report, not a reason for the generator to hang.
 */
function subtreeOf(project, rootId) {
  const seen = new Set([rootId]);
  const queue = [rootId];
  while (queue.length) {
    const current = queue.shift();
    const element = project.elements.find((e) => e.id === current);
    if (!element) continue;
    for (const edge of containmentEdgesOf(element)) {
      if (!seen.has(edge.child)) {
        seen.add(edge.child);
        queue.push(edge.child);
      }
    }
  }
  return seen;
}

function containmentEdgesOf(el) {
  const edges = [];
  const add = (feature, child, via) => {
    if (child !== undefined && child !== null) edges.push({ parent: el.id, feature, child, via });
  };
  for (const [feature, targets] of Object.entries(el.references ?? {})) {
    if (!isContainmentFeature(feature)) continue;
    for (const child of targets ?? []) add(feature, child, "reference");
  }
  for (const [feature, entries] of Object.entries(el.featureMaps ?? {})) {
    if (!isContainmentFeature(feature)) continue;
    for (const entry of entries ?? []) add(feature, entry?.value?.ref, "feature-map entry");
  }
  for (const [feature, entries] of Object.entries(el.maps ?? {})) {
    if (!isContainmentFeature(feature)) continue;
    for (const entry of entries ?? []) {
      if (entry?.key?.k === "ref") add(feature, entry.key.v, "map key");
      add(feature, entry?.value?.ref, "map value");
    }
  }
  return edges;
}

const describeEdge = (e) => `${e.parent}.${e.feature} -> ${e.child} (${e.via})`;

/**
 * The element and everything it owns, breadth-first, **the requested element first** — mirroring
 * `ApiChangeRecorder.containmentClosure`.
 *
 * <p>Head-first is not cosmetic on either side: `CreateDeleteOperation.modelElementId()` answers with
 * `elements.get(0)`, so the head is what every reader that asks for "the" element of a multi-element delete sees,
 * and it must be the subtree root the caller named rather than an arbitrary descendant. The JSON op this harness
 * emits carries the same list in the same order, so the same readers see the same head.
 *
 * <p>Cycle-safe by its visited set. A containment cycle is a violation — {@link containmentAcyclic} reports it —
 * but a delete that hangs on invalid state is a worse failure than one that removes the reachable set and lets the
 * invariant say so.
 */
function containmentClosure(project, rootId) {
  const byId = new Map(project.elements.map((e) => [e.id, e]));
  const ordered = [];
  const seen = new Set();
  const queue = [rootId];
  while (queue.length) {
    const id = queue.shift();
    if (seen.has(id)) continue;
    seen.add(id);
    const el = byId.get(id);
    if (!el) continue; // a containment edge to an element that is not here: nothing of ours to delete
    ordered.push(id);
    for (const edge of containmentEdgesOf(el)) queue.push(edge.child);
  }
  return ordered;
}

// ---- the shared in-memory server: a linear version chain, optimistic commit, on-demand head materialization ---------
function makeServer(bundle, genesisProject) {
  // versions[0] is the genesis (no ops); each accepted commit appends { id, ops }.
  const versions = [{ id: "v0", ops: [] }];
  const indexOf = (id) => versions.findIndex((v) => v.id === id);
  // The authoritative head state, maintained incrementally so the server can validate each change package before
  // accepting it (finding #1). Always referentially consistent by the invariant `commit` enforces below.
  let headState = JSON.stringify(genesisProject);
  // Idempotency-token → receipt (spec §14.3): a retried commit under the same token dedups to its recorded receipt.
  const tokens = new Map();
  return {
    head: () => versions[versions.length - 1].id,
    versionCount: () => versions.length,
    /** The accepted version chain as { id, sequence } — the INV-1 oracle checks it is contiguous + strictly increasing. */
    history: () => versions.map((v, i) => ({ id: v.id, sequence: i })),
    /** The ops between two versions (exclusive `from`, inclusive `to`) — what a client rebases its pending against. */
    getChanges(from, to) {
      const lo = indexOf(from);
      const hi = indexOf(to);
      const ops = [];
      for (let i = lo + 1; i <= hi; i++) ops.push(...versions[i].ops);
      return ops;
    },
    /** Optimistic commit with **server-side change-package validation** (finding #1): reject a stale base (someone
     *  committed first); then materialize what the package would produce at head and reject it if that state is not
     *  referentially consistent / reference-unique — the server never accepts a commit that would dangle a reference or
     *  duplicate a target. A rejection here is an oracle failure: a well-behaved client (well-formed delete scrub +
     *  finding-#3 well-formed merge re-record) must always produce a server-valid package. Only on both checks passing
     *  is a new version linearized and the authoritative head advanced.
     *
     *  <p>Idempotency token (spec §14.3): a repeated `token` returns the already-committed receipt — checked BEFORE the
     *  stale-base check (as `RepositoryService` does), so a retry of a commit whose ack was lost is de-duplicated even
     *  though its base is now stale. This is exactly-once for op families the merge algebra cannot dedup by value. */
    commit(expectedBase, changePackage, token) {
      if (token != null && tokens.has(token)) {
        return tokens.get(token); // exactly-once: already committed under this token
      }
      if (expectedBase !== this.head()) {
        throw { stale: true, expectedBase, head: this.head() };
      }
      const candidate = bundle.applyOps(headState, JSON.stringify(changePackage.operations));
      const parsed = JSON.parse(candidate);
      const invalid = referentialIntegrity(parsed) || referenceUniqueness(parsed);
      if (invalid) {
        throw { rejected: true, reason: invalid, expectedBase };
      }
      headState = candidate;
      const id = `v${versions.length}`;
      versions.push({ id, ops: changePackage.operations });
      const receipt = { version: id, branch: "main", sequence: versions.length - 1 };
      if (token != null) tokens.set(token, receipt);
      return receipt;
    },
    /** Materialize the head state via serial replay — the faithful way an actor reaches it: start at genesis and
     *  `applyIncoming` each accepted version's ops in order (no local pending, so it is a pure apply). This is the
     *  serial-replay reference the oracle compares against. */
    checkoutHead() {
      const session = bundle.openSession(JSON.stringify(genesisProject), "server", "v0");
      for (let i = 1; i < versions.length; i++) {
        session.applyIncoming(JSON.stringify(versions[i].ops), "PreferLocal", versions[i].id);
      }
      return JSON.parse(session.project());
    },
  };
}

// ---- one actor: the in-memory browser stores + the real WorkspaceHost loop over the transpiled engine ---------------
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

// A process-global, deterministic (call-order) idempotency-token minter — globally unique so a token survives a
// host rebuild (crash) without colliding with a fresh batch's token. Token values never enter an oracle; only their
// dedup behavior matters, so their determinism across runs is irrelevant (and holds anyway: call order is fixed).
let GLOBAL_TOKEN_SEQ = 0;
const defaultMintToken = () => `tok-${GLOBAL_TOKEN_SEQ++}`;

/** The WorkspaceHost offline loop, mirroring `vellum-client-web/src/runtime/workspace-host.ts` (as run-parity-store
 *  does) but with a real multi-version `endpoint` so head/getChanges/commit reflect the shared server. Includes the
 *  §14.3 idempotency-token lifecycle (mint write-ahead / reuse across retries + crash / clear on confirm), mirroring
 *  the real host, so a mid-commit ack-loss recovers exactly-once even for op families the merge algebra can't dedup. */
function workspaceHost({ bundle, store, pendingLog, endpoint, projectId, author, newCommitToken = defaultMintToken }) {
  const slot = store.projectSlot(projectId);
  let session = null;
  let commitToken = null; // the durable token for the current uncommitted batch, or null when none is in flight
  const header = (baseVersion) => ({ projectId, baseVersion, commitToken });
  /** Mint + write-ahead-persist a token on first use for this batch; reused across retries/crash; cleared on confirm. */
  const currentCommitToken = (baseVersion) => {
    if (commitToken === null) {
      commitToken = newCommitToken();
      pendingLog.writeHeader(header(baseVersion)); // durable before the RPC
    }
    return commitToken;
  };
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
        // Recover the in-flight token — but normalize a lingering token over empty pending to null (a crash between
        // clearing the pending log and clearing the token), so the next batch cannot be deduped to an old version.
        commitToken = records.length === 0 ? null : (h?.commitToken ?? null);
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
      const incoming = await endpoint.getChanges(base, head);
      const out = JSON.parse(session.applyIncoming(JSON.stringify(incoming), policy, head));
      if (out.status === "MERGED") await flush(head);
      return { version: head, ...out };
    },
    async commit(message) {
      const base = session.baseVersion();
      if (!session.hasPending()) return { status: "NOTHING_TO_COMMIT", version: base };
      const cp = JSON.parse(session.changePackageJson(author, message));
      const token = currentCommitToken(base); // write-ahead; reused across retries + crash, kept on a thrown rejection
      const receipt = await endpoint.commit(base, cp, token); // throws { stale:true } on a lost race
      session.markCommitted(receipt.version);
      commitToken = null; // confirmed: a fresh batch mints a new token
      await flush(receipt.version);
      return { status: "COMMITTED", version: receipt.version };
    },
    project: () => JSON.parse(session.project()),
    pending: () => JSON.parse(session.pending()),
    baseVersion: () => session.baseVersion(),
    hasPending: () => session.hasPending(),
  };
}

/**
 * The optimistic-commit-with-rebase loop the Java `ClientActor` runs: on a stale-base reject, update then retry.
 *
 * RETRY-POLICY: none, and it must stay that way. Two independent reasons, either sufficient:
 *
 * 1. It cannot race. The scheduler below runs one actor's step at a time on one thread against an in-memory
 *    server, so nothing can move head between this commit and its retry. There is no contention to back off from.
 * 2. Backoff would break determinism, which is this harness's whole contract — "a seeded PRNG; no `Math.random` /
 *    `Date`", so a failure reproduces from its seed. `SyncRetry` jitters with `Math.random` and bounds itself with
 *    a wall clock; adopting it here would make a failing seed stop reproducing.
 */
async function commitWithRebase(host) {
  for (let attempt = 0; attempt < 128; attempt++) {
    if (!host.hasPending()) return;
    try {
      await host.commit("edit");
      return;
    } catch (e) {
      if (e && e.stale) {
        await host.update("PreferLocal");
        continue;
      }
      // A validation rejection is not retryable — it means the client produced a server-invalid change package
      // (finding #1). Surface it as a distinct, seed-reproducible oracle failure rather than looping.
      if (e && e.rejected) throw new Error(`server rejected an invalid change package (${e.reason})`);
      throw e;
    }
  }
  throw new Error("commit did not converge after 128 rebases");
}

// ---- the seeded workload: abstract edit intents, realized against each actor's live state --------------------------
/**
 * A move intent carries two **fractions**, not two indices.
 *
 * <p>An index generated here would be generated against the spec rather than against the actor's live state, and
 * every actor's list is a different length by the time the intent is realized — so a fixed index would either
 * fall off the end (realizing as a no-op, which is the silent-narrowing failure this file exists to avoid) or
 * pin every move to the front of the list. The fractions are drawn from the seeded PRNG at plan time, so the run
 * stays a pure function of its seed; `moveWithin` turns them into a valid, non-identity pair against whatever
 * list the actor actually holds.
 */
const moveIntent = (rng) => ({ pickFrom: rng(), pickTo: rng() });

/**
 * Two distinct indices into a list of `length`, or `null` when the list cannot express a reordering at all.
 *
 * <p>The `null` matters more than the arithmetic. **A move over a list of fewer than two entries is a no-op that
 * still reports as driven**: it would encode as a well-formed `moveAttr` with `oldIndex === newIndex`, appear in
 * the run's family set, and prove nothing about ordering. Returning `null` makes `realize` emit no op at all, so
 * the family is counted only when a real reordering was committed.
 */
function moveWithin(length, intent) {
  if (length < 2) return null;
  const oldIndex = Math.min(length - 1, Math.floor(intent.pickFrom * length));
  let newIndex = Math.min(length - 2, Math.floor(intent.pickTo * (length - 1)));
  if (newIndex >= oldIndex) newIndex++; // skip the identity move — a move that moves nothing is not a move
  return { oldIndex, newIndex };
}

/**
 * A containment intent, or `null` to fall through to the ordinary families.
 *
 * <p>Layered **over** the existing generator rather than replacing a branch of it, so a containment scenario is
 * every other family plus containment rather than a different workload. That is what makes the two interesting
 * together: the point is not that a subtree can be built and torn down, it is that one actor is cascading a delete
 * while three others are editing, moving, mapping and deleting victims around it.
 *
 * <p>Like `moveIntent`, the choices that depend on live state are carried as **fractions** rather than indices.
 * An index generated here would be generated against the spec, and by the time the intent is realized each actor
 * holds a different set of its own creations — so a fixed index would either fall off the end (realizing as a
 * no-op, the silent narrowing this file exists to avoid) or pin every create to one parent. The id is generated
 * here, because it must be stable across a replay and unique across actors, which a fraction cannot give.
 *
 * <p>Parents are this actor's own creations **and the shared `victim-*` elements** still present in its checkout
 * — delete targets every other actor is also referencing and cascading. That is the deletable-owner shape, and it
 * was held back until 2026-12-08 because the second containment defect in the design ledger lived in it: a kept
 * cascade delete carried the element as the local side recorded it, so its reverse re-created an edge the merge had
 * dropped and reversing the accepted history stopped restoring genesis, which is check (5) here. `MergeRerecord`
 * now re-records a kept delete against what it removes; the Java generator widened in the same commit.
 */
function containmentIntent(rng, spec, actor, counters) {
  if (!spec.containment) return null;
  const roll = rng();
  if (roll < 0.30) {
    return { kind: "containedCreate", actor, id: `gen-${actor}-${counters.created++}`,
             rootRoll: rng(), pickParent: rng() };
  }
  if (roll < 0.38) return { kind: "subtreeDelete", actor, pickVictim: rng(), preferParent: rng() };
  // An edge from OUTSIDE the forest, pointing at something INSIDE it — and preferring a non-root, so it names a
  // child or a grandchild rather than the subtree head.
  //
  // This exists because the workload without it left the cascade's scrub unfalsifiable, which was measured rather
  // than suspected: narrowing the three inbound scans from the whole closure back to `new Set([rootId])` — undoing
  // the exact widening the containment cascade was written for — left all 29 scenarios GREEN. The reason is that
  // every other intent targets a stable `e*` or a shared `victim-*`, so the ONLY edge any created element ever had
  // was the `parts` edge from its own parent, which lives inside the closure and is skipped by design. Nothing
  // pointed into a subtree from outside, so a scrub that handles exactly that case could not be wrong.
  if (roll < 0.46) return { kind: "refContained", element: pick(rng, elementIds(spec)), actor, pickTarget: rng() };
  // Move a SHARED sprig between shared groves — the move-vs-move producer, and the one intent here whose ends are
  // not this actor's own creations. That is safe for the reason the note above gives: groves and sprigs are never
  // deleted, so this reaches the colliding-move shape without reaching the deletable-owner shape beside it.
  if (roll < 0.54) return { kind: "sharedReparent", actor, pickChild: rng(), pickGrove: rng() };
  // The two halves of a containment cycle, keyed on the actor rather than rolled. Even actors move `sprig-0`
  // under `sprig-1`; odd actors move `sprig-1` under `sprig-0`. Each half is legal in the state that records it
  // — both sprigs start under `grove-0` — and only the MERGE puts them together into `sprig-0 owns sprig-1 owns
  // sprig-0`.
  //
  // Keyed, not rolled, for the same reason every sprig starts in `grove-0`: leaving the pair possible is not the
  // same as making it happen. With destinations merely widened to include sprigs, no cycle composed in 79
  // scenarios even with move-vs-move grading removed entirely, so the shape has to be constructed on purpose.
  if (roll < 0.58) return { kind: "cycleHalf", actor, half: actor % 2 };
  return null;
}

function genIntent(rng, spec, actor, counters) {
  const ids = elementIds(spec);
  const element = pick(rng, ids);
  const contained = containmentIntent(rng, spec, actor, counters);
  if (contained) return contained;
  if (spec.victims) {
    // Adversarial: reference and delete a shared pool of victims, so concurrent runs collide on delete-vs-reference
    // and double-delete on every sync. The victim-referencing families are `content` (a feature-map entry) and
    // `mapPut` (a keyed-map value) as well as `refVictim`, so the delete scrub is exercised over all three edge
    // kinds rather than over references alone.
    const roll = rng();
    if (roll < 0.20) return { kind: "refVictim", element, target: pick(rng, victimIds(spec)) };
    if (roll < 0.36) return { kind: "deleteVictim", target: pick(rng, victimIds(spec)) };
    if (roll < 0.46) return { kind: "title", element, value: `t${counters.title++}` };
    if (roll < 0.54) return { kind: "count", element, value: Math.floor(rng() * 1000) };
    if (roll < 0.62) return { kind: "link", element, target: pick(rng, ids) };
    if (roll < 0.70) return { kind: "tag", element, value: `g${counters.tag++}` };
    if (roll < 0.78) return { kind: "content", element, target: pick(rng, victimIds(spec)) };
    if (roll < 0.86) {
      // Keyed on the victim, not on the rotating key space the non-adversarial branch uses. With a shared four-key
      // space a later put on the same key REPLACES the victim edge, so the edge rarely survived to the delete and
      // the map scrub below was never actually needed — measured, not assumed: with the rotating key the run stayed
      // green whether the scrub was there or not, which is unfalsifiable code. One key per victim means the edge
      // survives until something deletes it, so the scrub is on the path. Replacement (a non-null `oldValue`) is
      // still exercised, in the non-adversarial branch, where it is not competing with the delete case.
      const target = pick(rng, victimIds(spec));
      return { kind: "mapPut", element, key: `m-${target}`, target };
    }
    if (roll < 0.89) return { kind: "mapPutKeyed", element, keyTarget: pick(rng, victimIds(spec)), value: `kv${counters.mapValue++}` };
    if (roll < 0.92) return { kind: "moveTag", element, ...moveIntent(rng) };
    if (roll < 0.95) return { kind: "moveRef", element, ...moveIntent(rng) };
    if (roll < 0.97) return { kind: "moveContent", element, ...moveIntent(rng) };
    return { kind: "composite", element, shape: rng() < 0.5 ? "rename+tag" : "recount+note", counter: counters.composite++ };
  }
  const roll = rng();
  if (roll < 0.20) return { kind: "title", element, value: `t${counters.title++}` };
  if (roll < 0.32) return { kind: "count", element, value: Math.floor(rng() * 1000) };
  if (roll < 0.42) return { kind: "link", element, target: pick(rng, ids) };
  if (roll < 0.54) return { kind: "addRef", element, target: pick(rng, ids) };
  if (roll < 0.64) return { kind: "tag", element, value: `g${counters.tag++}` };
  if (roll < 0.74) return { kind: "content", element, value: `c${counters.content++}` };
  if (roll < 0.78) return { kind: "mapPut", element, key: `k${counters.mapKey++ % 4}`, value: `v${counters.mapValue++}` };
  if (roll < 0.82) return { kind: "mapPutKeyed", element, keyTarget: pick(rng, ids), value: `kv${counters.mapValue++}` };
  if (roll < 0.86) return { kind: "moveTag", element, ...moveIntent(rng) };
  if (roll < 0.90) return { kind: "moveRef", element, ...moveIntent(rng) };
  if (roll < 0.94) return { kind: "moveContent", element, ...moveIntent(rng) };
  return { kind: "composite", element, shape: rng() < 0.5 ? "rename+tag" : "recount+note", counter: counters.composite++ };
}

/** Realize an intent as a neutral wire op **list** against the actor's *current* state (so oldValue / index / the
 *  well-behaved-delete scrub are faithful). Returns `[]` for a no-op (e.g. a unique-reference add of an already-present
 *  target, or deleting an element the actor no longer has — the producer skips that mirror ApiChangeRecorder). */
function realize(host, intent, faultMode) {
  const project = host.project();
  const el = intent.element != null ? project.elements.find((e) => e.id === intent.element) : null;
  if (intent.element != null && !el) return [];
  if (intent.kind === "title") {
    return [{ op: "attribute", element: el.id, feature: "title", oldValue: el.attributes.title ?? null, newValue: { k: "s", v: intent.value } }];
  }
  if (intent.kind === "count") {
    return [{ op: "attribute", element: el.id, feature: "count", oldValue: el.attributes.count ?? null, newValue: { k: "i", v: intent.value } }];
  }
  if (intent.kind === "link") {
    const old = (el.references.link && el.references.link[0]) ?? null;
    if (old === intent.target) return [];
    return [{ op: "singleRef", element: el.id, feature: "link", bidirectional: false, opposite: null, oldValue: old, newValue: intent.target }];
  }
  if (intent.kind === "addRef" || intent.kind === "refVictim") {
    const refs = el.references.refs ?? [];
    if (faultMode === "orphan-ref") {
      // INJECTED finding-#1 fault (for the shrinker self-test only): reference an element that does not exist, so the
      // committed change package dangles and the rejecting server must refuse it. Guaranteed to fail any plan that
      // commits at least one reference edit — a clean, timing-independent planted bug for the delta-debugger.
      return [{ op: "multiRef", element: el.id, feature: "refs", bidirectional: false, opposite: null, isAdd: true, index: refs.length, values: ["ghost-0"], unique: true }];
    }
    if (refs.includes(intent.target)) return [];
    if (!project.elements.some((e) => e.id === intent.target)) return []; // don't reference an absent target
    return [{ op: "multiRef", element: el.id, feature: "refs", bidirectional: false, opposite: null, isAdd: true, index: refs.length, values: [intent.target], unique: true }];
  }
  if (intent.kind === "tag") {
    // Multi-valued attribute add, appended at the end. Each value is generated fresh, so `unique` never has to
    // arbitrate here -- what this exercises is the indexed add surviving rebase, not set semantics.
    const tags = el.multiAttributes?.tags ?? [];
    return [{ op: "multiAttr", element: el.id, feature: "tags", isAdd: true, index: tags.length, values: [{ k: "s", v: intent.value }], unique: true }];
  }
  if (intent.kind === "content") {
    // Feature-map add, appended at the end — a **datatype** entry outside the adversarial branch, a
    // **reference** entry pointing at a victim inside it.
    //
    // This comment used to say the opposite of the code, in both halves, and it is worth naming rather than
    // silently rewriting. It read: "The reference-valued variant is deliberately not generated here. `deleteVictim`
    // below scrubs inbound edges by walking `references` only, so a feature-map entry pointing at a victim would
    // outlive it" — which was true when it was written and stopped being true when the scrub learned feature maps
    // and the adversarial generator started emitting `{ kind: "content", target: <victim> }`. Both changes were
    // deliberate; neither came back to the comment that justified the old shape, so the file carried a written
    // reason for a restriction it no longer had, naming a function that no longer exists.
    const content = el.featureMaps?.content ?? [];
    if (intent.target) {
      if (!project.elements.some((e) => e.id === intent.target)) return []; // don't reference an absent target
      return [{ op: "featureMap", element: el.id, feature: "content", isAdd: true, index: content.length, entryFeature: "held", entryValue: { ref: intent.target } }];
    }
    return [{ op: "featureMap", element: el.id, feature: "content", isAdd: true, index: content.length, entryFeature: "note", entryValue: { dat: { k: "s", v: intent.value } } }];
  }
  if (intent.kind === "mapPut") {
    // Keyed map put. A map feature is keyed, not indexed: putting the same key twice replaces rather than appends,
    // so `oldValue` has to be read from live state or the reverse is wrong. Keys repeat on purpose (the generator
    // cycles a small key space), because a key space wide enough that every put is a fresh insert would never
    // exercise replacement, which is the only case where a map's `oldValue` can be non-null.
    const entries = el.maps?.index ?? [];
    const existing = entries.find((e) => e.key?.v === intent.key) ?? null;
    let newValue;
    if (intent.target) {
      if (!project.elements.some((e) => e.id === intent.target)) return []; // don't reference an absent target
      newValue = { ref: intent.target };
    } else {
      newValue = { dat: { k: "s", v: intent.value } };
    }
    if (existing && JSON.stringify(existing.value) === JSON.stringify(newValue)) return []; // already that value
    return [{ op: "map", element: el.id, feature: "index", key: { k: "s", v: intent.key },
              oldValue: existing ? existing.value : null, newValue }];
  }
  if (intent.kind === "mapPutKeyed") {
    // A map keyed by an ELEMENT. The model permits it (EMF `EObject` keys), and it is the one edge kind that does
    // not look like a reference until you remember keys can be edges at all. The key's wire form is a tagged
    // VALUE — `{k:"ref", v:"<id>"}` — not a `MapValue`, so it is shaped differently from the `{ref:"<id>"}` a
    // reference-valued entry carries. Held in its own feature so the two key kinds never share a map here.
    const entries = el.maps?.byElement ?? [];
    if (!project.elements.some((e) => e.id === intent.keyTarget)) return []; // don't key by an absent element
    const existing = entries.find((e) => e.key?.k === "ref" && e.key?.v === intent.keyTarget) ?? null;
    const newValue = { dat: { k: "s", v: intent.value } };
    if (existing && JSON.stringify(existing.value) === JSON.stringify(newValue)) return [];
    return [{ op: "map", element: el.id, feature: "byElement", key: { k: "ref", v: intent.keyTarget },
              oldValue: existing ? existing.value : null, newValue }];
  }
  if (intent.kind === "moveTag") {
    const tags = el.multiAttributes?.tags ?? [];
    const at = moveWithin(tags.length, intent);
    if (!at) return [];
    return [{ op: "moveAttr", element: el.id, feature: "tags", value: tags[at.oldIndex], oldIndex: at.oldIndex, newIndex: at.newIndex }];
  }
  if (intent.kind === "moveRef") {
    const refs = el.references?.refs ?? [];
    const at = moveWithin(refs.length, intent);
    if (!at) return [];
    return [{ op: "moveRef", element: el.id, feature: "refs", value: refs[at.oldIndex], oldIndex: at.oldIndex, newIndex: at.newIndex }];
  }
  if (intent.kind === "moveContent") {
    const content = el.featureMaps?.content ?? [];
    const at = moveWithin(content.length, intent);
    if (!at) return [];
    const entry = content[at.oldIndex];
    return [{ op: "moveFeatureMap", element: el.id, feature: "content", entryFeature: entry.feature, entryValue: entry.value,
              oldIndex: at.oldIndex, newIndex: at.newIndex }];
  }
  if (intent.kind === "composite") {
    // A composite over two sub-operations on **disjoint features** of one element. Disjoint is not a simplification
    // for its own sake: `realize` reads the actor's state once, so a second sub-operation on the same feature would
    // record an `oldValue` or an index taken from before the first one applied. The wrapper is what is under test
    // here — that a composite rebases, inverts and converges as a unit — and a sub-operation pair that has to be
    // sequenced to be correct would be testing this function's bookkeeping instead.
    const subOperations = intent.shape === "rename+tag"
      ? [
          { op: "attribute", element: el.id, feature: "title", oldValue: el.attributes.title ?? null, newValue: { k: "s", v: `x${intent.counter}` } },
          { op: "multiAttr", element: el.id, feature: "tags", isAdd: true, index: (el.multiAttributes?.tags ?? []).length, values: [{ k: "s", v: `xg${intent.counter}` }], unique: true },
        ]
      : [
          { op: "attribute", element: el.id, feature: "count", oldValue: el.attributes.count ?? null, newValue: { k: "i", v: 500 + intent.counter } },
          { op: "featureMap", element: el.id, feature: "content", isAdd: true, index: (el.featureMaps?.content ?? []).length, entryFeature: "note", entryValue: { dat: { k: "s", v: `xc${intent.counter}` } } },
        ];
    return [{ op: "composite", representative: el.id, label: intent.shape, subOperations }];
  }
  if (intent.kind === "deleteVictim") return cascadeDeleteOps(project, intent.target);
  if (intent.kind === "subtreeDelete") {
    // Delete one of THIS actor's own creations, chosen against live state (a cascade or a merged remote delete may
    // have taken some since the intent was planned). Same code path as a victim delete — the closure is what makes
    // it a subtree delete, not a different operation.
    const ours = ownCreated(project, intent.actor);
    if (!ours.length) return [];
    // Prefer an element that actually OWNS something, half the time. Same correction `genesis` makes for the move
    // families, for the same reason: a uniform pick over an actor's creations lands on a leaf most of the time,
    // and deleting a leaf is a perfectly good delete that is not a *subtree* delete — it encodes as a
    // single-element `createDelete`, counts as the `createDelete` family, and proves nothing about a cascade.
    // Measured: a uniform pick reached a multi-element delete in 3 of 29 scenarios, this bias in 6.
    const byId = new Map(project.elements.map((e) => [e.id, e]));
    const parents = ours.filter((id) => containmentEdgesOf(byId.get(id)).length > 0);
    const from = parents.length && intent.preferParent < 0.5 ? parents : ours;
    return cascadeDeleteOps(project, from[Math.min(from.length - 1, Math.floor(intent.pickVictim * from.length))]);
  }
  if (intent.kind === "refContained") {
    // A plain `refs` edge from a stable seed element into the actor's forest. Deliberately NOT a containment
    // feature: this is a cross-reference, the kind a delete has to scrub rather than follow, and making it
    // containment would put the seed element in the subtree instead of pointing at it.
    if (!el) return [];
    const byId = new Map(project.elements.map((e) => [e.id, e]));
    const contained = new Set(project.elements.flatMap(containmentEdgesOf).map((e) => e.child));
    const ours = ownCreated(project, intent.actor);
    // Prefer a NON-ROOT: an edge to the subtree head is cleared by a scan keyed on the root alone, so it says
    // nothing about the closure. An edge to a child or a grandchild is the case the widened scrub exists for.
    const deep = ours.filter((id) => contained.has(id));
    const from = deep.length ? deep : ours;
    if (!from.length) return [];
    const target = from[Math.min(from.length - 1, Math.floor(intent.pickTarget * from.length))];
    const refs = el.references.refs ?? [];
    if (refs.includes(target) || !byId.has(target)) return [];
    return [{ op: "multiRef", element: el.id, feature: "refs", bidirectional: false, opposite: null, isAdd: true,
              index: refs.length, values: [target], unique: true }];
  }
  if (intent.kind === "sharedReparent") {
    // The source is read from LIVE state, never assumed: this actor may have moved the sprig already, and a
    // merged remote move may have relocated it. Recording a stale `oldParent` would describe a move that never
    // happened — a generator defect that would surface as an engine convergence failure.
    const sprigs = sprigIds().filter((id) => project.elements.some((e) => e.id === id));
    if (!sprigs.length) return [];
    const child = sprigs[Math.min(sprigs.length - 1, Math.floor(intent.pickChild * sprigs.length))];
    const oldParent = project.elements.find(
      (e) => (e.references?.[CONTAINMENT_FEATURE] ?? []).includes(child));
    if (!oldParent) return [];
    // Destinations are groves AND other sprigs. Sprig-into-sprig is what lets a cycle exist at all: two actors
    // each moving one sprig under the other compose `sprig-0 owns sprig-1 owns sprig-0` at the merge, which is
    // the only way this workload can reach `containment-acyclic`. While destinations were groves only, both
    // containment invariants ran on every head and correctly reported nothing every time — `singleContainer`
    // could have returned null unconditionally and 79 of 79 would still have been green.
    //
    // Each move must stay legal in ITS OWN actor's state, or the cycle would come from a generator defect rather
    // than from concurrency: a destination inside the child's own subtree is excluded, which also excludes the
    // child itself. That leaves the cycle to be composed by the MERGE, which is the thing under test.
    const enclosed = subtreeOf(project, child);
    const destinations = [...groveIds(), ...sprigIds()].filter(
      (id) => id !== oldParent.id && !enclosed.has(id) && project.elements.some((e) => e.id === id));
    if (!destinations.length) return [];
    const newParent = project.elements.find((e) => e.id
      === destinations[Math.min(destinations.length - 1, Math.floor(intent.pickGrove * destinations.length))]);
    const oldIndex = (oldParent.references[CONTAINMENT_FEATURE] ?? []).indexOf(child);
    const newIndex = (newParent.references?.[CONTAINMENT_FEATURE] ?? []).length;
    return [{ op: "reparent", child, oldParent: oldParent.id, oldFeature: CONTAINMENT_FEATURE, oldIndex,
              newParent: newParent.id, newFeature: CONTAINMENT_FEATURE, newIndex }];
  }
  if (intent.kind === "cycleHalf") {
    const child = intent.half === 0 ? "sprig-0" : "sprig-1";
    const target = intent.half === 0 ? "sprig-1" : "sprig-0";
    const present = (id) => project.elements.some((e) => e.id === id);
    if (!present(child) || !present(target)) return [];
    const oldParent = project.elements.find(
      (e) => (e.references?.[CONTAINMENT_FEATURE] ?? []).includes(child));
    if (!oldParent || oldParent.id === target) return [];
    // Refuse the half this actor can already see is a cycle — the other half has reached it by merge. Recording
    // it would make the cycle a GENERATOR artefact rather than something concurrency composed, and the whole
    // claim is that neither actor could have known.
    if (subtreeOf(project, child).has(target)) return [];
    const newParent = project.elements.find((e) => e.id === target);
    const oldIndex = (oldParent.references[CONTAINMENT_FEATURE] ?? []).indexOf(child);
    const newIndex = (newParent.references?.[CONTAINMENT_FEATURE] ?? []).length;
    return [{ op: "reparent", child, oldParent: oldParent.id, oldFeature: CONTAINMENT_FEATURE, oldIndex,
              newParent: target, newFeature: CONTAINMENT_FEATURE, newIndex }];
  }
  if (intent.kind === "containedCreate") {
    if (project.elements.some((e) => e.id === intent.id)) return []; // already created (a replayed step)
    const created = newElement(intent.id);
    created.attributes.title = { k: "s", v: `created-${intent.actor}` };
    // Its own creations, and the shared victims still present here — see `containmentIntent` for why the victims.
    const victims = project.elements.filter((e) => e.id.startsWith("victim-")).map((e) => e.id);
    const parents = [...ownCreated(project, intent.actor), ...victims];
    // A root create when there is nowhere to put it, and otherwise a coin-flip, so the forest has more than one
    // tree rather than one ever-deepening chain.
    if (!parents.length || intent.rootRoll < 0.5) {
      return [{ op: "createDelete", isDelete: false, elements: [created] }];
    }
    const parent = project.elements.find(
      (e) => e.id === parents[Math.min(parents.length - 1, Math.floor(intent.pickParent * parents.length))]);
    const parts = parent.references?.[CONTAINMENT_FEATURE] ?? [];
    // Create INTO a parent as ONE composite: the element exists and is owned in the same breath, so a later delete
    // of the parent has a subtree to take with it. One operation because that is what a client doing `new Chapter()`
    // inside a book actually produces — and because a create and its containment edge arriving as two independently
    // rebasable operations is a different (and easier) test than the one this is for.
    return [{
      op: "composite",
      representative: parent.id,
      label: "contained-create",
      subOperations: [
        { op: "createDelete", isDelete: false, elements: [created] },
        { op: "multiRef", element: parent.id, feature: CONTAINMENT_FEATURE, bidirectional: false, opposite: null,
          isAdd: true, index: parts.length, values: [created.id], unique: true },
      ],
    }];
  }
  return [];
}

/** The elements an actor created and still holds, in project order — derived from live state, never tracked. */
function ownCreated(project, actor) {
  return project.elements.filter((e) => e.id.startsWith(`gen-${actor}-`)).map((e) => e.id);
}

/**
 * A well-behaved delete of `rootId` **and everything it contains** — the JS counterpart of
 * `ApiChangeRecorder.delete`: take the containment closure, scrub every inbound edge the actor can see into any
 * member of it, then remove the whole closure as ONE `createDelete`.
 *
 * <h2>"Counterpart", not "the same code", and the difference is load-bearing</h2>
 * The commit that added the cascade to `ApiChangeRecorder` claimed parity came free — that the recorder is inside
 * the browser transpile closure, so "the JS engine gets the identical cascade from the identical source rather
 * than from a second implementation kept in step". That is **not true of anything a browser runs**, and writing
 * this function is what established it. `ApiChangeRecorder` is compiled into the bundle, but the bundle's exported
 * `@JsType` surface is `MergeCoreBundle` + `WorkspaceSession`, neither of which mentions it; the browser client's
 * own editing API is `facade.edit(ops)`, which takes **wire operations the application already built**, and its
 * one delete helper (`removeFileOps` in `src/files/file-nodes.ts`) emits a bare single-element `createDelete`
 * with no closure and no inbound scrub at all.
 *
 * <p>So this really is a second implementation, and it is one deliberately: the alternative is to leave the
 * browser's cascade untested because the code that would provide it is unreachable. What it tests is the
 * **merge engine** against containment-shaped concurrent workloads — which is where both Java containment defects
 * actually lived — and not the transpiled recorder, which no browser calls. Whether the browser should have a
 * cascading delete at all is a product decision, recorded in the design ledger rather than settled here.
 *
 * <h2>Why one operation and not one per element</h2>
 * `CreateDeleteOperation` carries its elements precisely so `reverse()` can re-create them, so the whole closure
 * has to travel inside a single operation or the delete stops being invertible — and reverse-cancellation, which
 * this harness asserts on every run, is what would notice. It is also why the closure is computed on the client:
 * a server that expanded a single-element delete into a subtree would produce an operation that cannot rebuild
 * what it removed.
 *
 * <h2>The hazard the closure introduces, and the exact line that handles it</h2>
 * Widening the delete widens the scrub, and an edge from outside can name a **grandchild** — invisible to a scan
 * keyed on the root and stranded once the cascade removes it. So every scan below matches against the whole
 * `doomed` set, and one inbound list can name several doomed members at once, which is why the reference scrub
 * filters the list rather than removing a single index.
 *
 * <p>A source that is **itself inside the closure is skipped**, edges and all: it is going away, so there is
 * nothing to repair, and the parent's own `parts` list travels inside the embedded copy — which is what lets
 * `reverse()` put the subtree back together rather than restoring a heap of unrelated roots. That is mirrored from
 * `ApiChangeRecorder.inboundReferences`, and it is not an optimization: scrubbing an internal edge would make the
 * delete's inverse rebuild a flat set of elements with the tree structure erased.
 *
 * <p>The elements embedded are read from live state before any of these ops apply, and that is correct for the
 * same reason: the scrub never touches a closure member, so live state and post-scrub state agree on exactly the
 * elements being embedded.
 *
 * <h2>The inbound scans, and why there are three of them</h2>
 * "Every inbound edge" includes feature-map entries, which the Java scrub omitted until it was fixed, and KEYED
 * MAP entries — through the value **and** through the key — which this harness's scrub omitted until its
 * generator learned to create them. The old comment said keyed maps went unscrubbed only because nothing produced
 * one, that a scrub for an edge kind nothing creates would be unfalsifiable code, and that a future generator
 * producing them would "fail loudly rather than pass silently". The generator now produces them — adversarial
 * `mapPut` writes a victim-valued entry, keyed on the victim so a later put cannot quietly replace it — so the
 * promise stopped being a promise.
 *
 * <p>IT WAS NEARLY THROWN AWAY ON A MEASUREMENT, AND THAT IS THE PART WORTH KEEPING. The scrub was written, and
 * then the 19 base scenarios were run with it and without it:
 *
 * <pre>
 *   ref-valued map entries in committed packages          14
 *   deletes committed against a head already holding one   9
 *   committed states that dangled through a map            0   (with the scrub AND without it)
 * </pre>
 *
 * <p>Zero either way reads as unfalsifiable code, so it was removed — and the removal held for exactly as long as
 * it took to run `--soak`, where three of the forty extra scenarios died on
 * `server rejected an invalid change package (e0.index map value references absent victim-0)`. The scrub is
 * load-bearing; the base workload simply never reaches the interleaving that needs it, because what clears the
 * edge in the easy cases is the MERGE path (a rebased package carries the `map … newValue: null` the merger
 * re-recorded) and the soak's longer divergences produce deletes that never take that path.
 *
 * <p>A MEASUREMENT OVER A WORKLOAD IS A CLAIM ABOUT THAT WORKLOAD. "Removing it changed no outcome" was true of
 * the 19 base scenarios and false of the suite, and the two are indistinguishable from inside the smaller run. The
 * wider workload is what tells them apart, which is the whole reason `--soak` exists.
 *
 * <p>One thing the base run did establish, and it is independent of the above: raw `applyOps` of a bare
 * `createDelete` does NOT remove an inbound keyed-map edge — measured directly against the bundle — so the client
 * is genuinely responsible for this scrub, and the server-side referential-integrity check (which covers map
 * values and map keys) is what catches a client that shirks it. That check is what turned this from a silent
 * corruption into three named failures.
 */
function cascadeDeleteOps(project, rootId) {
  if (!project.elements.some((e) => e.id === rootId)) return []; // already gone locally
  const closure = containmentClosure(project, rootId);
  const doomed = new Set(closure);
  const ops = [];
  for (const src of project.elements) {
    if (doomed.has(src.id)) continue; // a source inside the closure goes away with it, edges and all
    for (const [feature, targets] of Object.entries(src.references ?? {})) {
      if (feature === "link") {
        if (doomed.has(targets[0])) {
          ops.push({ op: "singleRef", element: src.id, feature, bidirectional: false, opposite: null, oldValue: targets[0], newValue: null });
        }
      } else {
        // One inbound list can name SEVERAL doomed members at once — a list holding both a parent and its child —
        // so every doomed target is cleared from it, not just the one that put the edge on the list. Descending,
        // because a multiRef remove records the index it removed at and clearing a lower one first shifts the rest.
        for (let i = (targets ?? []).length - 1; i >= 0; i--) {
          if (doomed.has(targets[i])) {
            ops.push({ op: "multiRef", element: src.id, feature, bidirectional: false, opposite: null, isAdd: false, index: i, values: [targets[i]], unique: true });
          }
        }
      }
    }
  }
  for (const src of project.elements) {
    if (doomed.has(src.id)) continue;
    for (const [feature, entries] of Object.entries(src.featureMaps ?? {})) {
      // Descending: a featureMap remove records its index, and removing a lower one first shifts the rest.
      for (let i = (entries ?? []).length - 1; i >= 0; i--) {
        const entry = entries[i];
        if (doomed.has(entry?.value?.ref)) {
          ops.push({ op: "featureMap", element: src.id, feature, isAdd: false, index: i, entryFeature: entry.feature, entryValue: entry.value });
        }
      }
    }
  }
  for (const src of project.elements) {
    if (doomed.has(src.id)) continue;
    for (const [feature, entries] of Object.entries(src.maps ?? {})) {
      for (const entry of entries ?? []) {
        // A keyed map holds an edge in its VALUE and can hold one in its KEY, and BOTH are scrubbed here. The
        // key case was added when the generator learned to produce element-valued keys; removing an entry by
        // key is the same operation either way — put `null` at that key — so the two branches differ only in
        // what they match on.
        const valueEdge = doomed.has(entry?.value?.ref);
        const keyEdge = entry?.key?.k === "ref" && doomed.has(entry.key.v);
        if (valueEdge || keyEdge) {
          ops.push({ op: "map", element: src.id, feature, key: entry.key, oldValue: entry.value, newValue: null });
        }
      }
    }
  }
  // One delete carrying every element's state, head first, so `reverse()` re-creates the whole subtree.
  const byId = new Map(project.elements.map((e) => [e.id, e]));
  ops.push({ op: "createDelete", isDelete: true, elements: closure.map((id) => byId.get(id)) });
  return ops;
}

// ---- the logical scheduler: a seeded plan of actor steps (diverge, then contend) -----------------------------------
function plan(spec, rng, counters) {
  const steps = [];
  for (let r = 0; r < spec.rounds; r++) {
    const order = shuffle(rng, Array.from({ length: spec.actors }, (_, i) => i));
    for (const a of order) {
      const n = 1 + Math.floor(rng() * spec.editsMax);
      for (let k = 0; k < n; k++) {
        steps.push({ actor: a, kind: "edit", intent: genIntent(rng, spec, a, counters) });
        // Crash mid-edit (before committing) so the durable pending log must be replayed on reopen.
        if (spec.crashProbability && rng() < spec.crashProbability) steps.push({ actor: a, kind: "crash" });
      }
    }
    for (const a of order) steps.push({ actor: a, kind: "commit" });
  }
  return steps;
}

// ---- the oracle: convergence (== serial-replay head), referential integrity, reference uniqueness ------------------
// Convergence is **semantic** equality (as the Java oracle's `InMemoryProject.equals` is), not byte equality: the
// feature-keyed maps (`attributes` / `references` / …) are unordered, so their key insertion order is legitimately
// apply-order-dependent and must be normalized away — while **value-array order is preserved** (an ordered multi-ref /
// multi-attribute list *is* semantic, so a real ordering divergence still fails). Element identity is a set, so the
// `elements` array is sorted by id before comparing.
function canonicalKeys(x) {
  if (Array.isArray(x)) return x.map(canonicalKeys); // preserve array order — value lists are semantic
  if (x && typeof x === "object") {
    const out = {};
    for (const k of Object.keys(x).sort()) out[k] = canonicalKeys(x[k]);
    return out;
  }
  return x;
}
function normalizeProject(project) {
  const elements = project.elements.map(canonicalKeys).sort((a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
  return JSON.stringify({ elements });
}
const converged = (a, b) => normalizeProject(a) === normalizeProject(b);

/**
 * Dangling-edge detection over **every** structure that can hold an element id, mirroring the Java
 * `ReferentialIntegrityConstraint`.
 *
 * <p>This checked `references` alone, exactly as its Java counterpart did, and for the same reason: both were
 * written when references were the only edge kind and neither learned about feature maps or keyed maps. The
 * harness's simulated server validates commits with this function, so the simulation was *also* accepting change
 * packages that dangle — the one place a stricter-than-production server would have caught the production defect,
 * had it not shared the blind spot.
 *
 * <p>A keyed map's **key** is an edge too: the model permits element-valued keys. That clause was written at the
 * same time as the others and was **structurally unable to fire** until the generator learned to produce such a
 * key. It read `entry.key.ref`, which is `undefined` for every key there has ever been: a map VALUE is a
 * `MapValue` (`{ref:"<id>"}` or `{dat:…}`), but a map KEY is a tagged VALUE (`{k:"ref", v:"<id>"}`), because
 * `WireCodec` encodes it with `encodeValue`, where an element id is simply the `ref` kind. Two edge kinds, two
 * shapes, one reader — so the check that existed to catch a dangling key could not see one.
 *
 * <p>It was found the way the comment on the delete scrub said it would be: the generator started emitting
 * element-valued keys, and the promise that this would "fail loudly rather than pass silently" was tested. It
 * did not. 19/19 base and 59/59 soak stayed green over 177 and 2,218 committed key edges respectively, **two of
 * them dangling** — accepted by the simulated server, which validates with this very function. Reading the shape
 * correctly turns those two into named failures.
 *
 * <p>The reason it survived is worth keeping, because it is the general case: with the delete scrub in place
 * nothing dangles, so a blind clause and a correct one behave identically. Reverting this fix while keeping the
 * scrub is green — **a wrong check is observable only where the defect it looks for actually occurs**, and a
 * codebase that never produces that defect preserves the wrong check indefinitely.
 */
function referentialIntegrity(project) {
  const present = new Set(project.elements.map((e) => e.id));
  const absent = (id) => id !== undefined && id !== null && !present.has(id);
  for (const el of project.elements) {
    for (const targets of Object.values(el.references ?? {})) {
      for (const t of targets) if (absent(t)) return `${el.id} references absent ${t}`;
    }
    for (const [feature, entries] of Object.entries(el.featureMaps ?? {})) {
      for (const entry of entries ?? []) {
        if (absent(entry?.value?.ref)) return `${el.id}.${feature} feature-map entry references absent ${entry.value.ref}`;
      }
    }
    for (const [feature, entries] of Object.entries(el.maps ?? {})) {
      for (const entry of entries ?? []) {
        if (absent(entry?.value?.ref)) return `${el.id}.${feature} map value references absent ${entry.value.ref}`;
        // A map KEY and a map VALUE are shaped differently on the wire, and reading them the same way is how this
        // clause spent its whole life unable to fire. A value is a `MapValue` — `{ref:"<id>"}` or `{dat:…}`. A key
        // is a tagged VALUE — `{k:"ref", v:"<id>"}` — because `WireCodec` encodes it with `encodeValue`, where an
        // element id is just the `ref` kind. The original clause read `entry.key.ref`, which is `undefined` for
        // every key there has ever been, so it was a dangling-edge check that could not detect a dangling edge.
        if (entry?.key?.k === "ref" && absent(entry.key.v)) return `${el.id}.${feature} map key references absent ${entry.key.v}`;
      }
    }
  }
  return null;
}
function referenceUniqueness(project) {
  for (const el of project.elements) {
    for (const [feature, targets] of Object.entries(el.references ?? {})) {
      if (new Set(targets).size !== targets.length) return `${el.id}.${feature} names a target twice`;
    }
  }
  return null;
}

/**
 * Containment invariant (spec §8.5), mirroring `SingleContainerConstraint`: an element is contained **at most
 * once**. Two parents cannot both own it, and one parent cannot list it twice.
 *
 * <p>Counted per **edge occurrence**, not per distinct parent, so a child listed twice under one feature is a
 * violation as surely as one owned by two parents.
 *
 * <p>This is a check over materialized state rather than a rule over an operation pair, and that is the only place
 * it can live. Two actors moving one element into two different parents each record a well-formed operation on a
 * *different* owner, so the pairwise detector never pairs them and the merge grades zero decisions — which is what
 * `ConcurrentReparentIsNotGradedTest` records on the Java side. The state is what tells you, so the state is what
 * is asked.
 */
/**
 * What the containment invariants SAW, across the whole run.
 *
 * <p>`containment-acyclic` is not a failure here, and that is a decision rather than an omission: server-side it
 * is a SOFT conflict — advisory, computed after the fact by `SoftConflictService` and reported to an operator —
 * and `APublishedContainmentPolicyIsWhatTheServerChecksTest` deliberately builds a two-actor cycle and asserts
 * the check finds it AT A HEAD. A head holding a cycle is a state the system expects to be able to hold. A soak
 * that failed on one would be asserting something the design does not claim.
 *
 * <p>So the cycle is counted instead, and the count carries the floor: a run that observes none has either
 * stopped producing the shape or stopped detecting it, and those are the two ways this check becomes a
 * decoration.
 */
const CONTAINMENT_OBSERVED = { cyclicHeads: 0, containmentScenarios: 0 };

function singleContainer(project) {
  const containersOf = new Map();
  for (const edge of project.elements.flatMap(containmentEdgesOf)) {
    if (!containersOf.has(edge.child)) containersOf.set(edge.child, []);
    containersOf.get(edge.child).push(edge);
  }
  for (const [child, edges] of containersOf) {
    if (edges.length > 1) {
      return `element ${child} is contained ${edges.length} times: ${edges.map(describeEdge).join(", ")}`;
    }
  }
  return null;
}

/**
 * Containment invariant (spec §8.5), mirroring `ContainmentAcyclicConstraint`: containment has no cycles.
 *
 * <p>The shape that produces one is a merge, not an operation: one actor moves `X` under `Y` while another moves
 * `Y` under `X`. Each side alone is acyclic, no operation in the package is wrong and no *pair* of operations is
 * wrong either, so grading pairs cannot catch it.
 *
 * <p>**There is no separate reachability check, and not because they are the same claim.** "Every element is
 * reachable from a root" is *implied* by acyclicity — walk backwards along incoming containment edges; no element
 * can repeat without a cycle and the project is finite, so the walk halts at an element with no container, which
 * is a root. It does not imply it back: root `R` contains `A`, `A` contains `B`, `B` contains `A` leaves
 * everything reachable and still cyclic. So acyclicity already covers reachability and a second check would report
 * a subset of these under another name.
 *
 * <p>**What neither invariant catches: an element orphaned by a delete.** A child left behind by a delete has no
 * incoming containment edge, which makes it a *root*, and a root is legal — a beheaded subtree and a legitimate
 * top-level element are the same state. That is a structural limit rather than a gap to close here, and it is the
 * measured reason the equivalent Java falsification row was withdrawn: injecting a one-level-only cascade did not
 * fail the adversarial tier, because the descendants it stranded were legal. What catches an incomplete cascade in
 * this harness is reverse-cancellation, not these.
 *
 * <p>The walk is **iterative**. A containment chain can be as deep as the model, and a recursive walk would trade
 * a reported cycle for a stack overflow on exactly the pathological input this looks for.
 */
function containmentAcyclic(project) {
  const children = new Map();
  for (const el of project.elements) children.set(el.id, containmentEdgesOf(el).map((e) => e.child));

  const UNVISITED = 0;
  const ON_PATH = 1;
  const DONE = 2;
  const state = new Map();
  for (const start of children.keys()) {
    if ((state.get(start) ?? UNVISITED) !== UNVISITED) continue;
    const path = [start];
    const cursors = [0];
    state.set(start, ON_PATH);
    while (path.length) {
      const current = path[path.length - 1];
      const kids = children.get(current) ?? [];
      const cursor = cursors.pop();
      if (cursor < kids.length) {
        cursors.push(cursor + 1);
        const child = kids[cursor];
        if (!children.has(child)) continue; // dangling target — referentialIntegrity's concern, not ours
        const childState = state.get(child) ?? UNVISITED;
        if (childState === ON_PATH) {
          const cycle = path.slice(path.indexOf(child));
          return `containment cycle: ${[...cycle, cycle[0]].join(" -> ")}`;
        }
        if (childState === UNVISITED) {
          state.set(child, ON_PATH);
          path.push(child);
          cursors.push(0);
        }
      } else {
        state.set(current, DONE);
        path.pop();
      }
    }
  }
  return null;
}

const normalizePending = (ops) => JSON.stringify(ops.map(canonicalKeys));

// ---- the extra oracle layers (design note §"the extra oracle layers"): reverse-cancellation, INV-1, algebra axiom,
//      detector self-agreement. They drive the transpiled engine's operation-inversion algebra and conflict detector
//      *directly* (bundle.applyOps / reverseOps / conflictSeverity) on the **real ops the run produced** — the same
//      properties the Java `ConvergenceOracle` asserts (checks 5–8). ----------------------------------------------------

/** (4) Serial-replay reference, cross-checked across two engine entry points: replaying the whole accepted history onto
 *  genesis via the raw `applyOps` reproduces the same head the incremental `applyIncoming` replay (`checkoutHead`) does,
 *  so the replicas agree on the *right* state, not merely on *a* state. */
function serialReplay(bundle, genesisJson, allOpsJson, head) {
  const replayed = JSON.parse(bundle.applyOps(genesisJson, allOpsJson));
  return converged(replayed, head) ? null : "raw applyOps replay of the history disagrees with the applyIncoming head";
}

/** The references the generator writes as single-valued: one target at most, as Ecore's upper bound of 1 says. */
const SINGLE_VALUED = new Set(["link"]);

/** No single-valued reference holds more than one target — the rule the Java `WellFormedness` check calls single-valued. */
function singleValued(project) {
  for (const el of project.elements) {
    for (const [feature, targets] of Object.entries(el.references ?? {})) {
      if (SINGLE_VALUED.has(feature) && targets.length > 1) return `${el.id}.${feature} holds ${targets.length} targets`;
    }
  }
  return null;
}

/**
 * (9) Well formed at **every** accepted version, not only at the head: referential integrity, reference uniqueness, a
 * single container and single-valued references, each version materialized by replaying its operations onto the one
 * before. The browser engine's counterpart of the Java `WellFormedness.everyVersion` (design ledger, 2026-12-09): an
 * oracle that reads only the final head cannot see a version that was broken and repaired later, and the Java check
 * found dangling references in five of 24 live-harness runs that every end-state oracle had passed. The simulated
 * server already refuses a package that dangles or duplicates a reference, so the first two can only fire here if that
 * guard is wrong; the other two are new to every version. Cycles stay observed and not asserted, as above.
 */
function wellFormedAtEveryVersion(bundle, genesisJson, server) {
  const history = server.history();
  let state = genesisJson;
  for (let i = 1; i < history.length; i++) {
    state = bundle.applyOps(state, JSON.stringify(server.getChanges(history[i - 1].id, history[i].id)));
    const project = JSON.parse(state);
    const problem = referentialIntegrity(project) || referenceUniqueness(project) || singleContainer(project)
      || singleValued(project);
    if (problem) return `${history[i].id}: ${problem}`;
  }
  return null;
}

/** (5) Reverse-cancellation: apply the whole history forward, then its inverses back-to-front — must land back on
 *  genesis. Proves the accepted history (merge commits included — finding #3 re-records them well-formed) is cleanly
 *  invertible. `reverseOps` inverts each op in place, so the caller reverses the *list* order to apply them back-to-front. */
function reverseCancellation(bundle, genesisJson, allOps) {
  const head = bundle.applyOps(genesisJson, JSON.stringify(allOps));
  const invBackToFront = bundle.reverseOps(JSON.stringify(allOps.slice().reverse()));
  const restored = JSON.parse(bundle.applyOps(head, invBackToFront));
  return converged(restored, JSON.parse(genesisJson)) ? null : "reversing the accepted history did not restore genesis";
}

/** (6) INV-1 (no lost update): the accepted version chain is contiguous, single-parent, strictly increasing. */
function inv1(history) {
  for (let i = 0; i < history.length; i++) {
    if (history[i].id !== `v${i}`) return `version #${i} is ${history[i].id}, expected v${i} (non-contiguous chain)`;
    if (history[i].sequence !== i) return `version ${history[i].id} sequence ${history[i].sequence} ≠ ${i} (not strictly increasing)`;
  }
  return null;
}

/**
 * The operation families **this harness's generator emits** — eleven of the twelve `WireCodec` encodes. Every oracle here
 * is a statement about the ops a run actually produced, so each is exactly as broad as the generator feeding it,
 * and a generator that never emits a family makes all of them narrower without making any of them fail.
 *
 * <p>That is not hypothetical, and it happened at two levels. This harness ran for its whole life emitting four
 * families: `featureMap` was never generated at all and `multiAttr` only inside one hand-written scenario, while
 * the summary line claimed the accepted history was "serial-replay- / reverse-cancellation- / INV-1- / algebra- /
 * detector-sound" without qualification. All five claims were true, and all five were about two thirds of the
 * operation set. Then the docstring that recorded that fix made the identical mistake one level up: it opened
 * *"the six operation families the engine defines"*, and `WireCodec` encodes eleven. So the summary line's
 * *"spanning all 6 operation families (asserted, not assumed)"* was asserted and not assumed, and was a breadth
 * claim over 6 of 11 that read as exhaustive because of the word *all*.
 *
 * <p>The constant was renamed first, because the list was accurate about what the generator did and the name was
 * the part that overstated; the generator was widened afterwards. **Doing it in that order is the point.** A rename
 * makes the missing half visible while it is still missing, and a widening done under the old name would have gone
 * from one true-sounding claim to another with nothing in between to tell you which one you were reading.
 *
 * <p>Widening needed one change to the seed MODEL rather than to the probabilities: see `genesis`. Every indexed
 * feature now starts with two entries, because a move over a list of fewer than two is a no-op that still reports
 * as driven. Before that change the three move families reached the oracles in 2–3 of the 19 scenarios; after it,
 * 13–16 — and turning up their roll probability instead would have bought more attempts at a list still too short.
 *
 * <p>Coverage is asserted **across the suite** rather than per scenario, and the distinction is deliberate. Which
 * families a single seeded run emits is a property of that interleaving: several of the nineteen fixed seeds
 * genuinely do not reach every family, and raising the generator's probabilities until they happened to would be
 * fitting the workload to the seed list rather than verifying anything. The suite-wide union is deterministic given
 * fixed seeds, so this is a real assertion and not a softened one — and the per-scenario counts printed beside it
 * keep a future narrowing visible instead of silent.
 *
 * <p><b>The twelfth is `reparent`, and it is now emitted</b> — in containment scenarios, over the shared grove
 * fixture `genesis` seeds. It was excluded for a reason that has since become false: this docstring used to say
 * that move-vs-move is ungraded and that putting a reparent here would turn the soak red on a known defect. The
 * Java-side record it cited, `ConcurrentReparentIsNotGradedTest`, was renamed to `ConcurrentReparentIsGradedTest`
 * and now asserts the opposite — one decision, and a merged state with the child in exactly one container.
 *
 * <p>The exclusion outlived its reason by the usual mechanism: the workload could not produce the pair, so
 * nothing here failed when the pair started being graded, so nothing prompted a re-read of the comment that said
 * why it was excluded. <b>A justification that names a test is only as current as the last time someone opened
 * that test.</b>
 */
const GENERATED_FAMILIES = [
  "attribute", "composite", "createDelete", "featureMap", "map",
  "moveAttr", "moveFeatureMap", "moveRef", "multiAttr", "multiRef", "reparent", "singleRef",
];

/**
 * How many families `WireCodec` encodes — the denominator the summary line reports against, **derived from the
 * codec's own source** rather than written down here.
 *
 * <p>Written down, this number is wrong the moment an operation is added, and wrong in the direction that reads
 * as good news: a generator covering 11 of 13 still prints a reassuring fraction. That is the same failure as the
 * two the `GENERATED_FAMILIES` docstring records, one level further out again — the hand-maintained count. So it
 * is read off `decodeOp`'s switch, which is the closed set of tags the engine can decode and therefore exactly
 * what "the families the engine encodes" means.
 *
 * <p>Throws rather than guesses. A scan that silently found nothing would report `0` and make the fraction
 * meaningless in the same quiet way; a scan that found a plausible-but-wrong region would be worse. The floor is
 * a sanity bound on the parse, not a claim about the engine.
 */
function encodedFamilies() {
  const root = resolve(dirname(fileURLToPath(import.meta.url)), "..", "..");
  const src = readFileSync(
    resolve(root, "repository-core/src/main/java/com/humanfactor/emf/repository/transport/WireCodec.java"), "utf8");
  const at = src.indexOf("public static AbstractOperation decodeOp(");
  if (at < 0) throw new Error("engine-soak: cannot find WireCodec.decodeOp — the family denominator is underived");
  const body = src.slice(at, src.indexOf("\n    }", at));
  const tags = new Set([...body.matchAll(/case "([A-Za-z]+)" ->/g)].map((m) => m[1]));
  if (tags.size < 10) {
    throw new Error(`engine-soak: only ${tags.size} op tags found in WireCodec.decodeOp — the scan is broken, `
      + "not the engine");
  }
  for (const family of GENERATED_FAMILIES) {
    if (!tags.has(family)) {
      throw new Error(`engine-soak: this harness generates "${family}", which WireCodec.decodeOp does not decode`);
    }
  }
  return tags.size;
}

const ENCODED_FAMILIES = encodedFamilies();

/**
 * Distinctions the **family** list cannot express, because they live inside one family.
 *
 * <p>`GENERATED_FAMILIES` is a completeness claim at family granularity, and that granularity is too coarse in at
 * least one place: a `map` op is a `map` op whether its key is a string or an element, so a run that stopped
 * producing element-valued keys entirely would still report `map` as covered. Measured rather than assumed —
 * disabling `mapPutKeyed` left **19/19 base and 59/59 soak green**, with only the histogram's `map=18` quietly
 * dropping to `map=14` and nothing reading it.
 *
 * <p>That matters more than an ordinary coverage hole because of what the element-keyed shape is for. A map key
 * is encoded by `WireCodec.encodeValue`, so it travels as a tagged value — `{k:"ref", v:"<id>"}` — where a
 * reference-valued map ENTRY is a `MapValue`, `{ref:"<id>"}`. Reading the two the same way is the defect
 * {@link referentialIntegrity} carried for its whole life, and the only reason this harness can now detect it is
 * that something generates the shape. **A guard that depends on a workload needs the workload asserted, or the
 * guard quietly reverts to the state it was fixed from.**
 *
 * <p>Each probe is a name and a predicate over a committed operation. Coverage is asserted across the suite, like
 * the family list, and the counts print beside it so a narrowing stays visible.
 */
const SHAPE_PROBES = [
  { name: "map-key-is-element", matches: (o) => o?.op === "map" && o?.key?.k === "ref" },
  // The other half of the same argument, found by asking what else this list was missing. The delete scrub
  // removes a keyed-map entry whose VALUE is a reference, and that branch is load-bearing — three soak scenarios
  // die without it. It is load-bearing only while something generates a ref-valued entry, and nothing asserted
  // that: swapping `{ref: victim}` for a datatype left 19/19 and 59/59 green with the scrub reduced to code that
  // cannot be wrong because it can no longer run.
  { name: "map-value-is-reference", matches: (o) => o?.op === "map" && o?.newValue?.ref !== undefined },
  // Containment, and the same argument a third time. A `createDelete` is a `createDelete` whether it carries one
  // element or a subtree, and a `composite` is a `composite` whether or not it parents what it created — so the
  // family list would report both as covered on a run that had quietly stopped building trees. These two are what
  // make the containment invariants and the widened cascade load-bearing rather than code that cannot be wrong
  // because it can no longer run, which is precisely the state the two probes above were added to end.
  { name: "containment-subtree-delete",
    matches: (o) => o?.op === "createDelete" && o?.isDelete === true && (o?.elements?.length ?? 0) > 1 },
  { name: "contained-create",
    matches: (o) => o?.op === "composite"
      && (o?.subOperations ?? []).some((s) => s?.op === "multiRef" && s?.feature === CONTAINMENT_FEATURE && s?.isAdd) },
  // The deletable-owner shape, both halves, and the argument a fourth time. `contained-create` is satisfied by a
  // create under the actor's own element, and `containment-subtree-delete` by a cascade of its own subtree, so a
  // run that stopped parenting under shared victims — exactly the narrowing in force until 2026-12-08 — would pass
  // both. These two name the victim, so the second containment defect's shape stays on the workload.
  { name: "contained-create-under-victim",
    matches: (o) => o?.op === "composite"
      && (o?.subOperations ?? []).some((s) => s?.op === "multiRef" && s?.feature === CONTAINMENT_FEATURE && s?.isAdd
        && String(s?.element).startsWith("victim-")) },
  { name: "victim-cascade",
    matches: (o) => o?.op === "createDelete" && o?.isDelete === true && (o?.elements?.length ?? 0) > 1
      && String(o?.elements?.[0]?.id).startsWith("victim-") },
];

/** (7) Algebra axiom `(o⁻¹)⁻¹ = o` per committed operation — the involution the merger's rerecord phase relies on. */
function algebraAxiom(bundle, allOps) {
  for (let i = 0; i < allOps.length; i++) {
    const twice = JSON.parse(bundle.reverseOps(bundle.reverseOps(JSON.stringify([allOps[i]]))));
    if (normalizePending(twice) !== normalizePending([allOps[i]])) return `op #${i} (${allOps[i].op}) violates (o⁻¹)⁻¹ == o`;
  }
  return null;
}

/** (8) Detector self-agreement: the conflict detector is symmetric — `conflictSeverity(a,b) == conflictSeverity(b,a)` —
 *  on the real ops the run produced, bounded to a seed-fixed prefix (the check is O(n²); the pairwise
 *  `FineGrainedConflictStrategy` is the detector surface the bundle exposes). */
function detectorSelfAgreement(bundle, allOps) {
  const n = Math.min(allOps.length, 24);
  for (let i = 0; i < n; i++) {
    const ai = JSON.stringify(allOps[i]);
    for (let j = i; j < n; j++) {
      const bj = JSON.stringify(allOps[j]);
      if (bundle.conflictSeverity(ai, bj) !== bundle.conflictSeverity(bj, ai)) return `detector asymmetric on ops #${i},#${j}`;
    }
  }
  return null;
}

/**
 * Runs one scenario. When `stepsOverride` is given, it **replays** that exact step list instead of generating a fresh
 * plan from the seed (the intents are already fixed in the steps, so replay consumes no PRNG and is deterministic) —
 * this is what lets the shrinker minimize a captured failing plan. Always returns `{ problems, versions, elements,
 * steps }` and never throws: a server rejection or any unexpected error is recorded as a problem, so a failing run is
 * still inspectable (and shrinkable) rather than an exception.
 */
async function runScenario(bundle, spec, stepsOverride) {
  const rng = rngFor(spec.seed);
  const counters = { title: 0, tag: 0, content: 0, mapKey: 0, mapValue: 0, composite: 0, created: 0 };
  const seedModel = genesis(spec);
  const server = makeServer(bundle, seedModel);
  const endpoint = {
    headOf: async () => server.head(),
    getChanges: async (from, to) => server.getChanges(from, to),
    commit: async (expectedBase, cp, token) => server.commit(expectedBase, cp, token),
  };
  const problems = [];
  const steps = stepsOverride ?? plan(spec, rng, counters);
  let headElements = 0;
  let families = [];
  let shapes = [];

  // An actor keeps its durable stores so its host can be rebuilt (a crash) from them; `.host` is the live host.
  const actors = [];
  const buildHost = (a) =>
    workspaceHost({ bundle, store: a.store, pendingLog: a.pendingLog, endpoint, projectId: spec.projectId, author: `actor-${a.i}` });
  for (let i = 0; i < spec.actors; i++) {
    const a = { i, store: memWorkspaceStore(), pendingLog: memPendingLog() };
    a.host = buildHost(a);
    await a.host.open(seedModel, "v0");
    actors.push(a);
  }

  // Simulate a crash: capture the durable state, discard the host, rebuild it over the SAME stores, and reopen (which
  // replays the pending log onto the snapshot). The recovered pending must equal what was durable pre-crash.
  async function crash(a) {
    const before = normalizePending(a.host.pending());
    a.host = buildHost(a);
    await a.host.open(); // no initialBase → recover from snapshot + pending log
    if (normalizePending(a.host.pending()) !== before) problems.push(`actor-${a.i} lost pending across a crash`);
  }

  try {
    // Run the plan (fresh or replayed). `spec.faultMode` is normally undefined; the shrinker self-test sets it.
    for (const step of steps) {
      const a = actors[step.actor];
      if (!a) continue; // a step naming a dropped actor (shrinker over an actor-reduced spec) is a no-op
      if (step.kind === "edit") {
        const ops = realize(a.host, step.intent, spec.faultMode);
        if (ops.length) await a.host.record(ops);
      } else if (step.kind === "crash") {
        await crash(a);
      } else {
        await commitWithRebase(a.host);
      }
    }

    // Drain everyone to one head with no pending (bounded fixed-point).
    let drained = false;
    for (let iter = 0; iter < 100 && !drained; iter++) {
      for (const a of actors) {
        await a.host.update("PreferLocal");
        if (a.host.hasPending()) await commitWithRebase(a.host);
      }
      for (const a of actors) await a.host.update("PreferLocal");
      drained = actors.every((a) => a.host.baseVersion() === server.head() && !a.host.hasPending());
    }

    // Oracle.
    if (!drained) problems.push("did not drain to a common head");
    const head = server.checkoutHead();
    headElements = head.elements.length;
    for (let i = 0; i < actors.length; i++) {
      if (!converged(actors[i].host.project(), head)) problems.push(`actor-${i} diverged from head`);
    }
    const ri = referentialIntegrity(head);
    if (ri) problems.push(`referential integrity: ${ri}`);
    const ru = referenceUniqueness(head);
    if (ru) problems.push(`reference uniqueness: ${ru}`);
    // The containment invariants, on every head — not only on containment scenarios. Nothing else writes `parts`,
    // so they are inert elsewhere for the same structural reason `ContainmentPolicy.defaults()` makes the Java
    // constraints inert, and running them unconditionally means a workload that starts producing containment
    // somewhere unexpected is checked rather than exempted.
    const sc = singleContainer(head);
    if (sc) problems.push(`single-container: ${sc}`);
    // Observed, not asserted — see CONTAINMENT_OBSERVED. `single-container` above IS still a failure: the
    // move-vs-move grading exists to stop two actors giving one child two parents, so a head with two is a
    // defect in the thing that grading is for, not an advisory finding.
    if (spec.containment) CONTAINMENT_OBSERVED.containmentScenarios++;
    const ca = containmentAcyclic(head);
    if (ca) CONTAINMENT_OBSERVED.cyclicHeads++;

    // The extra oracle layers, on the real ops the run produced (driving the transpiled engine's algebra + detector).
    const genesisJson = JSON.stringify(seedModel);
    const allOps = server.getChanges("v0", server.head());
    const allOpsJson = JSON.stringify(allOps);
    const checks = [
      ["serial replay", serialReplay(bundle, genesisJson, allOpsJson, head)],
      ["reverse-cancellation", reverseCancellation(bundle, genesisJson, allOps)],
      ["INV-1", inv1(server.history())],
      ["algebra axiom (o⁻¹)⁻¹=o", algebraAxiom(bundle, allOps)],
      ["detector self-agreement", detectorSelfAgreement(bundle, allOps)],
      ["well formed at every version", wellFormedAtEveryVersion(bundle, genesisJson, server)],
    ];
    families = [...new Set(allOps.map((o) => o.op))].sort();
    shapes = SHAPE_PROBES.filter((probe) => allOps.some((o) => probe.matches(o))).map((probe) => probe.name);
    for (const [name, problem] of checks) if (problem) problems.push(`${name}: ${problem}`);

    if (problems.length && process.env.WA_DEBUG) {
      const a0 = normalizeProject(actors[0].host.project());
      const mutuallyEqual = actors.every((a) => normalizeProject(a.host.project()) === a0);
      console.error(`  [debug] actors mutually equal: ${mutuallyEqual}; actor-0 == replay: ${a0 === normalizeProject(head)}`);
      for (let i = 0; i < actors.length; i++) {
        for (const el of actors[i].host.project().elements) {
          const other = head.elements.find((e) => e.id === el.id);
          if (JSON.stringify(canonicalKeys(el)) !== JSON.stringify(canonicalKeys(other))) {
            console.error(`  [debug] actor-${i} el ${el.id}:\n     actor : ${JSON.stringify(el)}\n     replay: ${JSON.stringify(other)}`);
          }
        }
      }
    }
  } catch (e) {
    // A non-retryable outcome (e.g. the server rejecting an invalid change package) surfaces here. Record it as a
    // problem rather than throwing, so the run stays inspectable and the shrinker can minimize toward it.
    problems.push(`threw: ${e && e.message ? e.message : e}`);
  }
  return { problems, versions: server.versionCount(), elements: headElements, steps, families, shapes };
}

// ---- mid-commit crash recovery: idempotent re-commit ---------------------------------------------------------------
// The hardest crash window the edit-time crash axis does NOT cover: the client sends a commit, the **server accepts it**
// (a new version is linearized), and *then* the ack is lost — the tab reloads / the worker dies / the network drops
// before `markCommitted` + flush. On reopen the durable pending still sits at the old base, but the server head has
// already advanced by that very commit. Recovery must be **idempotent**: reconciling must recognize the pending is
// already in head and converge WITHOUT re-committing it a second time. A non-idempotent client would double-apply the
// edit (a spurious extra version), which the version-count oracle below catches directly. This mirrors the desktop
// `SynchronizationController`'s at-least-once→exactly-once commit recovery, now asserted for the browser host loop.
async function commitCrashScenario(bundle) {
  const problems = [];
  const spec = { elements: 3, victims: 0 };
  const genesisProject = genesis(spec);
  const server = makeServer(bundle, genesisProject);
  let faulted = false;
  const endpoint = {
    headOf: async () => server.head(),
    getChanges: async (from, to) => server.getChanges(from, to),
    commit: async (expectedBase, cp, token) => {
      const receipt = server.commit(expectedBase, cp, token); // the server accepts + linearizes (recording the token)…
      if (!faulted) {
        faulted = true; // …then, exactly once, the ack is lost before the client records it (the mid-commit crash).
        throw new Error("connection dropped after the server committed (ack lost)");
      }
      return receipt;
    },
  };
  const actor = { store: memWorkspaceStore(), pendingLog: memPendingLog() };
  const build = () => workspaceHost({ bundle, store: actor.store, pendingLog: actor.pendingLog, endpoint, projectId: "wa", author: "actor-0" });
  actor.host = build();
  await actor.host.open(genesisProject, "v0");

  const op = { op: "attribute", element: "e0", feature: "title", oldValue: { k: "s", v: "e0" }, newValue: { k: "s", v: "committed-once" } };
  await actor.host.record([op]);
  let threw = false;
  try {
    await actor.host.commit("edit");
  } catch {
    threw = true; // the injected ack-loss — the client believes the commit failed
  }
  if (!threw) problems.push("the injected mid-commit ack-loss did not surface");
  if (server.versionCount() !== 2) problems.push(`server should have accepted exactly one commit, has ${server.versionCount() - 1}`);
  if (!actor.host.hasPending()) problems.push("pending was dropped when the commit ack failed (must stay intact for retry)");

  // Crash: rebuild the host over the SAME durable stores and reopen (recovers the pending at the old base). Then drain.
  actor.host = build();
  await actor.host.open();
  // RETRY-POLICY: none — the single-actor recovery drain, on the same single-threaded seeded harness as above.
  // One actor exists at this point, so there is nothing to lose a race to.
  for (let i = 0; i < 16; i++) {
    await actor.host.update("PreferLocal"); // pulls the server's already-committed version (our own lost commit)
    if (actor.host.hasPending()) {
      try {
        await actor.host.commit("retry");
      } catch (e) {
        if (!(e && e.stale)) throw e;
      }
    }
    if (actor.host.baseVersion() === server.head() && !actor.host.hasPending()) break;
  }

  // Oracle: recovery was idempotent and correct.
  if (actor.host.hasPending()) problems.push("actor still has pending after recovery");
  if (actor.host.baseVersion() !== server.head()) problems.push("actor did not reach head after recovery");
  if (server.versionCount() !== 2) {
    problems.push(`recovery RE-COMMITTED the already-accepted change — server now has ${server.versionCount() - 1} commits, expected 1 (not idempotent)`);
  }
  const head = server.checkoutHead();
  const title = head.elements.find((e) => e.id === "e0")?.attributes?.title?.v;
  if (title !== "committed-once") problems.push(`head title is ${JSON.stringify(title)}, expected "committed-once"`);
  if (!converged(actor.host.project(), head)) problems.push("actor diverged from head after recovery");
  return { problems };
}

// ---- mid-commit crash recovery for a NON-idempotent op — needs the idempotency token, not merge dedup -------------
// The attribute case above recovers exactly-once because the merge normalizer elides the rerecorded no-op. A **bag**
// (non-unique) multi-valued add cannot be deduped by the algebra — re-applying it legitimately appends the value again
// (that is correct bag semantics for two *different* actors). So after a mid-commit ack-loss, the client's own re-commit
// would double-append UNLESS the server de-duplicates it by the durable idempotency token (spec §14.3). This scenario
// proves the client's token lifecycle drives exactly-once through the full crash → recover → drain loop, deterministically
// — the deterministic counterpart to the live-E2E HTTP proof. Without the token it would fail (a second version, a
// doubled list); the token is what makes it exactly-once.
async function commitCrashTokenScenario(bundle) {
  const problems = [];
  const genesisProject = genesis({ elements: 1, victims: 0 });
  const server = makeServer(bundle, genesisProject);
  let faulted = false;
  const endpoint = {
    headOf: async () => server.head(),
    getChanges: async (from, to) => server.getChanges(from, to),
    commit: async (expectedBase, cp, token) => {
      const receipt = server.commit(expectedBase, cp, token); // accepts + records the token…
      if (!faulted) {
        faulted = true; // …then the ack is lost (the mid-commit crash)
        throw new Error("connection dropped after the server committed (ack lost)");
      }
      return receipt;
    },
  };
  const actor = { store: memWorkspaceStore(), pendingLog: memPendingLog() };
  const build = () => workspaceHost({ bundle, store: actor.store, pendingLog: actor.pendingLog, endpoint, projectId: "wa", author: "actor-0" });
  actor.host = build();
  await actor.host.open(genesisProject, "v0");

  // A NON-unique multi-attribute add: applied twice it appends "x" twice — the observable double the token must prevent.
  const bagAdd = { op: "multiAttr", element: "e0", feature: "tags", isAdd: true, index: 0, values: [{ k: "s", v: "x" }], unique: false };
  await actor.host.record([bagAdd]);
  try {
    await actor.host.commit("bag add");
  } catch {
    /* the injected ack-loss */
  }

  // Crash → recover → re-commit. The recovery retries the COMMIT first (as the client does after an uncertain commit):
  // the re-commit carries the SAME durable token, and the server checks the token before the base — so it dedups to the
  // already-committed version even though the local base (v0) is now stale, WITHOUT the client double-applying its own
  // change via an update/merge. (Committing first is exactly `commitWithRebase`; an update-first loop would append the
  // bag value a second time locally before the dedup, which is the very divergence the token+commit-first path avoids.)
  actor.host = build();
  await actor.host.open();
  await commitWithRebase(actor.host);
  await actor.host.update("PreferLocal"); // settle at head (already there after the deduped commit)

  // Oracle: exactly-once — the bag holds "x" ONCE (not twice), and no spurious second version was appended.
  if (server.versionCount() !== 2) {
    problems.push(`recovery double-committed the bag add — server has ${server.versionCount() - 1} commits, expected 1 (the token did not dedup)`);
  }
  const head = server.checkoutHead();
  const tags = head.elements.find((e) => e.id === "e0")?.multiAttributes?.tags ?? [];
  // Count occurrences of the added value, not the list's total length. The length form read `tags.length !== 1`
  // and was really an assertion about the genesis model — it went red the moment genesis seeded the indexed
  // features, reporting a double-apply that had not happened. **The property under test is that this one value
  // appears once**, and stating it that way is both what the scenario means and immune to the baseline moving.
  const added = tags.filter((t) => t?.v === "x").length;
  if (added !== 1) problems.push(`bag "tags" holds "x" ${added} times after recovery, expected exactly 1 (double-applied)`);
  if (actor.host.hasPending()) problems.push("actor still has pending after recovery");
  if (!converged(actor.host.project(), head)) problems.push("actor diverged from head after recovery");
  return { problems };
}

// ---- the containment invariants, proven against states this workload cannot reach ---------------------------------
/**
 * The two containment invariants are **inert on the torture workload**, and this scenario is what stops that from
 * making them decoration.
 *
 * <h2>Why they still do not fire above, and what changed under them</h2>
 * The generator now emits concurrent reparents over the shared grove fixture, so move-vs-move <em>is</em>
 * produced. It does not produce a <b>violation</b>, and that is the engine working rather than the workload
 * failing: two actors moving one sprig to different groves is graded as one decision and the merge lands the
 * child in exactly one container, which is what `ConcurrentReparentIsGradedTest` pins on the Java side.
 *
 * <p>The older version of this note said the opposite — that move-vs-move was ungraded and that emitting a
 * reparent here would turn the soak red on a known defect — and cited a test by a name that no longer exists.
 * It was true when written and became false when the grading landed, which nothing here could notice, because a
 * workload that cannot produce the shape also cannot notice the shape changing.
 *
 * <p><b>The cycle is now produced, and it is no longer a failure.</b> Two changes, and the second is the one
 * that mattered. Sprigs can contain sprigs, so a generated move may target any grove or any sprig outside the
 * child's own subtree — 54 sprig-into-sprig moves across the 79 scenarios. That removed the structural reason a
 * loop was impossible and produced no loops at all, which was established by experiment rather than argued:
 * `ReservationContributors.containers` was injected to stop reserving a container for a reparent — the grading
 * that makes move-vs-move a conflict — the bundle rebuilt, and the soak stayed **79 of 79 green**.
 *
 * <p>So the pair is now **forced** rather than left possible, keyed on the actor: even actors move `sprig-0`
 * under `sprig-1`, odd actors move `sprig-1` under `sprig-0`, each half legal in the state that records it and
 * only the merge putting them together. That is the same deliberate construction that makes move-vs-move
 * producible — every sprig starts in `grove-0` on purpose — applied to the shape above it. **2 of 20
 * containment scenarios now end on a cyclic head.**
 *
 * <p><b>And a cyclic head does not fail this soak</b>, because the system does not claim it cannot happen.
 * Server-side `containment-acyclic` is a SOFT conflict — advisory, computed after the fact by
 * `SoftConflictService` — and `APublishedContainmentPolicyIsWhatTheServerChecksTest` deliberately builds a
 * two-actor cycle and asserts the check finds it AT A HEAD. Asserting acyclicity here was asserting something
 * stronger than the design, and it went unnoticed only because the workload could not produce a counterexample.
 *
 * <p>What replaces the assertion is a count with a floor: a `--soak` run in which no head held a cycle fails.
 * That covers both ways this decays — the generator stopping, or the check stopping — and it is falsifiable in
 * the way the old arrangement was not. `containmentAcyclic` returning `null` unconditionally now turns the run
 * red on the floor AND on the hand-built states below; before this change, the identical injection left 79 of 79
 * green, exactly as the blind map-key clause in {@link referentialIntegrity} survived for its whole life.
 *
 * <p>`singleContainer` is still a hard failure, and deliberately: the move-vs-move grading exists to stop two
 * actors giving one child two parents, so a head with two is a defect in the thing that grading is for rather
 * than an advisory finding. The two constraints are not the same kind of claim and are no longer treated as one.
 *
 * <h2>What this asserts instead</h2>
 * Hand-built states, no engine and no actors: a clean tree is accepted, a child in two parents is reported, a
 * child listed twice by ONE parent is reported (occurrences, not distinct parents), a two-element cycle is
 * reported, and a self-containment is reported. Five states the torture workload cannot produce and the
 * invariants must decide correctly — which is what makes breaking either function observable.
 */
function containmentInvariantScenario() {
  const problems = [];
  const node = (id, parts) => {
    const el = newElement(id);
    if (parts) el.references[CONTAINMENT_FEATURE] = parts;
    return el;
  };
  const check = (name, project, invariant, shouldReport) => {
    const got = invariant(project);
    if (shouldReport && !got) problems.push(`${name}: the invariant reported nothing`);
    if (!shouldReport && got) problems.push(`${name}: the invariant reported "${got}" on a legal state`);
  };

  // A legal forest: two roots, a chain of depth three under one of them. Neither invariant may object.
  const clean = { elements: [node("r0", ["a"]), node("a", ["b"]), node("b"), node("r1")] };
  check("clean forest / single-container", clean, singleContainer, false);
  check("clean forest / acyclic", clean, containmentAcyclic, false);

  // Two parents owning one child — the merge-produced state no operation pair is wrong in.
  check("two parents", { elements: [node("p0", ["c"]), node("p1", ["c"]), node("c")] }, singleContainer, true);

  // ONE parent listing the child twice. Counted per edge occurrence, so this is a violation too — the point
  // `SingleContainerConstraint` makes against `KeyedUniquenessConstraint`, which counts distinct elements instead.
  check("one parent twice", { elements: [node("p", ["c", "c"]), node("c")] }, singleContainer, true);

  // A cycle, and a self-cycle. Both reachable only from a merge; both must be named rather than hung on.
  check("two-element cycle", { elements: [node("x", ["y"]), node("y", ["x"])] }, containmentAcyclic, true);
  check("self-containment", { elements: [node("s", ["s"])] }, containmentAcyclic, true);

  // A containment edge to an element that is not here is referentialIntegrity's business, not the cycle walk's —
  // and it must not throw or loop on the way past.
  check("dangling containment edge", { elements: [node("d", ["gone"])] }, containmentAcyclic, false);

  // ---- all four edge-bearing structures, because the workload only ever writes one of them ----
  //
  // The generator builds containment with `references.parts` and nothing else, so three of the four branches in
  // `containmentEdgesOf` are unreachable from the torture scenarios — measured: deleting the feature-map branch
  // outright left 29 of 29 green. That is the same blind spot `referentialIntegrity` carried for its whole life,
  // in a walk written specifically to avoid repeating it, and a comment promising the other three kinds are
  // handled is worth exactly what the last such promise was.
  //
  // Each state below hides the SECOND container in a different structure, so a walk that reads references alone
  // calls every one of them clean.
  const fmChild = (id, child) => {
    const el = newElement(id);
    el.featureMaps[CONTAINMENT_FEATURE] = [{ feature: "held", value: { ref: child } }];
    return el;
  };
  const mapValueChild = (id, child) => {
    const el = newElement(id);
    el.maps[CONTAINMENT_FEATURE] = [{ key: { k: "s", v: "slot" }, value: { ref: child } }];
    return el;
  };
  const mapKeyChild = (id, child) => {
    // The key, not the value — a tagged VALUE (`{k:"ref"}`), shaped differently from a MapValue (`{ref}`), which
    // is the precise confusion that left the dangling-key clause in `referentialIntegrity` unable to ever fire.
    const el = newElement(id);
    el.maps[CONTAINMENT_FEATURE] = [{ key: { k: "ref", v: child }, value: { dat: { k: "s", v: "x" } } }];
    return el;
  };
  check("second container via feature-map entry",
    { elements: [node("p", ["c"]), fmChild("q", "c"), node("c")] }, singleContainer, true);
  check("second container via map value",
    { elements: [node("p", ["c"]), mapValueChild("q", "c"), node("c")] }, singleContainer, true);
  check("second container via map key",
    { elements: [node("p", ["c"]), mapKeyChild("q", "c"), node("c")] }, singleContainer, true);
  // And a cycle that closes through a non-reference structure, so the acyclic walk needs the same four branches.
  check("cycle closing through a feature-map entry",
    { elements: [node("x", ["y"]), fmChild("y", "x")] }, containmentAcyclic, true);
  return { problems };
}

// ---- replay + shrink (design note step 5: keep shrinking in engine-soak) ----------------------------------------------------
// A captured failing plan (its `spec` + `steps`) is deterministically replayable, so a failure can be *minimized*: a
// classic delta-debugger (ddmin) removes steps while the run still fails, converging on a minimal reproducer. Because
// replay consumes no PRNG and the oracle is pure, `fails()` is a stable predicate — the reduction is deterministic and
// the minimal step list is itself a runnable regression fixture. This is the mechanism the design note relies on to
// shrink a real (browser-storage/multi-process) failure back in the deterministic engine-soak tier: capture seed + plan, replay + shrink here.
async function fails(bundle, spec, steps) {
  const r = await runScenario(bundle, spec, steps);
  return r.problems.length > 0;
}

/** ddmin over the step list: repeatedly drop a chunk (its complement) while the run still fails, refining granularity. */
async function shrink(bundle, spec, steps) {
  let current = steps.slice();
  let granularity = 2;
  while (current.length > 1) {
    const chunk = Math.ceil(current.length / granularity);
    let reduced = false;
    for (let i = 0; i < current.length; i += chunk) {
      const complement = current.slice(0, i).concat(current.slice(i + chunk));
      if (complement.length && complement.length < current.length && (await fails(bundle, spec, complement))) {
        current = complement;
        granularity = Math.max(granularity - 1, 2);
        reduced = true;
        break;
      }
    }
    if (!reduced) {
      if (granularity >= current.length) break;
      granularity = Math.min(current.length, granularity * 2);
    }
  }
  return current;
}

// ---- runner --------------------------------------------------------------------------------------------------------
const soak = process.argv.includes("--soak");
const bundle = loadMergeCoreBundle();

// Self-test for replay + shrink: inject a known bug (a reference edit that points at a non-existent element — a
// finding-#1 violation the rejecting server must catch), confirm the *full* plan fails, then shrink it and confirm
// (a) the minimal plan still fails, (b) it is far smaller, and (c) it is deterministic (two shrinks agree). This
// validates the shrinker end to end without waiting for a real regression — the delta-debugger is exercised against a
// planted failure whose minimal form is a short reference-edit-then-commit sequence.
if (process.argv.includes("--selftest-shrink")) {
  // Sweep seeds in a fixed order (deterministic) and take the first whose full fault-injected plan fails, so the
  // self-test does not depend on a hand-picked magic seed.
  const scale = { projectId: "wa", actors: 4, rounds: 5, editsMax: 4, elements: 4, victims: 3, crashProbability: 0, faultMode: "orphan-ref" };
  let spec = null;
  let full = null;
  for (let seed = 1; seed <= 60; seed++) {
    const candidate = { ...scale, seed, name: `fault:orphan-ref seed=${seed}` };
    const run = await runScenario(bundle, candidate);
    if (run.problems.length > 0) {
      spec = candidate;
      full = run;
      break;
    }
  }
  if (!spec) {
    console.error("selftest-shrink: injected fault did NOT fail any swept seed — the self-test is not exercising the shrinker");
    process.exit(1);
  }
  console.log(`selftest-shrink: planted fault first fails at ${spec.name}`);
  const min1 = await shrink(bundle, spec, full.steps);
  const min2 = await shrink(bundle, spec, full.steps);
  const stillFails = await fails(bundle, spec, min1);
  const deterministic = JSON.stringify(min1) === JSON.stringify(min2);
  const shrank = min1.length < full.steps.length;
  console.log(`selftest-shrink: full plan ${full.steps.length} steps → minimal ${min1.length} steps`);
  console.log(`  minimal repro still fails: ${stillFails}`);
  console.log(`  shrink is deterministic (two runs agree): ${deterministic}`);
  console.log(`  minimal plan: ${min1.map((s) => (s.kind === "edit" ? s.intent.kind : s.kind)).join(" · ")}`);
  if (stillFails && deterministic && shrank) {
    console.log("\nreplay + shrink self-test: PASS — a planted finding-#1 fault is deterministically minimized to a small runnable reproducer ✓");
    process.exit(0);
  }
  console.error("\nreplay + shrink self-test: FAIL");
  process.exit(1);
}

const specs = [];
const base = { projectId: "wa", actors: 3, rounds: 4, editsMax: 3, elements: 5, victims: 0, crashProbability: 0 };
// Clean convergence.
for (let seed = 1; seed <= 6; seed++) specs.push({ ...base, seed, name: `convergence seed=${seed}` });
specs.push({ ...base, actors: 4, rounds: 6, editsMax: 5, elements: 6, seed: 42, name: "deep-divergence seed=42" });
specs.push({ ...base, actors: 5, rounds: 5, editsMax: 4, elements: 4, seed: 99, name: "high-contention seed=99" });
// Adversarial: a shared victim pool that actors reference and delete → delete-vs-reference + double-delete on sync.
const adv = { ...base, actors: 4, rounds: 5, editsMax: 4, elements: 4, victims: 3 };
for (let seed = 1; seed <= 4; seed++) specs.push({ ...adv, seed, name: `adversarial seed=${seed}` });
// Crash / restart: actors crash mid-edit and recover from their durable pending log, then must still converge.
const crashy = { ...base, actors: 4, rounds: 5, editsMax: 4, elements: 5, crashProbability: 0.3 };
for (let seed = 1; seed <= 4; seed++) specs.push({ ...crashy, seed, name: `crash seed=${seed}` });
// Combined: adversarial + crash.
for (let seed = 1; seed <= 3; seed++) specs.push({ ...adv, crashProbability: 0.3, seed, name: `adversarial+crash seed=${seed}` });
// Containment: actors build and tear down real containment forests while everything above goes on around them.
// Three layers, because the interesting part is what containment collides WITH rather than containment alone —
// a subtree delete next to another actor's victim delete is a different interleaving from one next to an attribute
// edit, and a crash mid-cascade is a third. Every layer carries the full ordinary workload underneath it.
// A containment FOREST has to accumulate before it can be torn down: depth three needs one actor to create a root,
// create under it, then create under *that*, and an actor holding two creations cannot express the third. The
// other layers edit a seed model that is already the size it will ever be, so they need no run-up; this one does.
//
// THE FIRST VERSION OF THIS WORKLOAD BUILT NOTHING DEEPER THAN A PAIR, and it passed. Creates at 18% of intents
// against deletes at 10% left each actor holding about two elements, and every committed cascade was a parent and
// a single child — 8 of them, none larger. That is the shape in which the widened scrub CANNOT be wrong: matching
// against the whole `doomed` set, and clearing several targets from one inbound list, are both reachable only when
// a cascade has a GRANDCHILD. The code the containment closure was added for was running as nothing, under a
// green suite and a satisfied shape probe, which is this file's recurring failure and not a new one.
//
// What fixed it was the create:delete RATE, not this scale — measured by separating them:
//
//   creates 18% / deletes 10%, rounds 5   cascades: 8x2                 <- no grandchild at any scale
//   creates 30% / deletes  8%, rounds 5   cascades: 6x2, 2x3
//   creates 30% / deletes  8%, rounds 6   cascades: 9x2, 3x3, 1x4
//   creates 30% / deletes  8%, rounds 7   cascades: 8x2, 6x3, 1x5       <- 29 s base tier, vs 23 s at rounds 6
//
// So the rates are what put the grandchild path on the workload and the rounds only deepen what is already there.
// Rounds 6 is where that stops being worth its runtime: it reaches depth 4, and this is a gate step whose budget
// is the whole workflow's. The `containment-subtree-delete` probe holds the floor at "some multi-element delete
// was committed" — the DEPTH is not separately asserted, so a future narrowing back to pairs would pass it. Said
// plainly because the run above is exactly that narrowing, caught by a measurement rather than by a check.
const contained = { ...base, actors: 4, rounds: 6, editsMax: 4, elements: 4, containment: true };
for (let seed = 1; seed <= 4; seed++) specs.push({ ...contained, seed, name: `containment seed=${seed}` });
for (let seed = 1; seed <= 3; seed++) specs.push({ ...contained, victims: 3, seed, name: `containment+adversarial seed=${seed}` });
for (let seed = 1; seed <= 3; seed++) {
  specs.push({ ...contained, victims: 3, crashProbability: 0.3, seed, name: `containment+adversarial+crash seed=${seed}` });
}
if (soak) {
  for (let seed = 1000; seed < 1020; seed++) specs.push({ ...base, actors: 5, rounds: 8, editsMax: 5, elements: 6, seed, name: `soak seed=${seed}` });
  for (let seed = 2000; seed < 2020; seed++) specs.push({ ...adv, crashProbability: 0.3, actors: 5, rounds: 8, editsMax: 5, seed, name: `soak-adversarial+crash seed=${seed}` });
  // Ten, where the other two soak layers get twenty, and the asymmetry is the cost of what these scenarios are.
  // Every other layer edits a fixed seed model, so its cost per scenario is flat; a containment scenario CREATES,
  // so it ends three to four times larger and every per-op oracle above pays for it. Ten of them at this scale
  // buy the interleavings twenty would and cost half as much, and the tier is a gate step whose budget is the
  // whole workflow's.
  for (let seed = 3000; seed < 3010; seed++) {
    specs.push({ ...contained, victims: 3, crashProbability: 0.3, actors: 5, rounds: 8, editsMax: 5, seed, name: `soak-containment seed=${seed}` });
  }
}

let failures = 0;
/** How many seeded scenarios actually committed each op family — the subject the oracles above ran over. */
const familyScenarios = new Map(GENERATED_FAMILIES.map((f) => [f, 0]));
const shapeScenarios = new Map(SHAPE_PROBES.map((p) => [p.name, 0]));
for (const spec of specs) {
  let result;
  try {
    result = await runScenario(bundle, spec);
  } catch (e) {
    console.log(`FAIL  ${spec.name}  (threw: ${e.message || e})`);
    failures++;
    continue;
  }
  const ok = result.problems.length === 0;
  if (!ok) failures++;
  for (const f of result.families ?? []) familyScenarios.set(f, (familyScenarios.get(f) ?? 0) + 1);
  for (const sh of result.shapes ?? []) shapeScenarios.set(sh, (shapeScenarios.get(sh) ?? 0) + 1);
  // A scenario that missed a family is not a failure — see GENERATED_FAMILIES — but it is named, so a workload quietly
  // narrowing to a subset cannot pass as a full-coverage run.
  const missed = GENERATED_FAMILIES.filter(
    (f) => !(result.families ?? []).includes(f) && !(f === "createDelete" && !spec.victims && !spec.containment));
  const detail = ok
    ? `${result.versions} versions, ${result.elements} elements converged${missed.length ? `; no ${missed.join("/")}` : ""}`
    : result.problems.join("; ");
  console.log(`${ok ? "PASS" : "FAIL"}  ${spec.name}  (${detail})`);
}

// Suite-wide op-family coverage: every oracle above is only as broad as the ops it ran over, so assert what those
// ops actually were. Deterministic given the fixed seed list.
{
  const uncovered = GENERATED_FAMILIES.filter((f) => familyScenarios.get(f) === 0);
  const ok = uncovered.length === 0;
  if (!ok) failures++;
  const counts = GENERATED_FAMILIES.map((f) => `${f}=${familyScenarios.get(f)}`).join(" ");
  console.log(`${ok ? "PASS" : "FAIL"}  every op family reached the oracles  (${ok ? counts : `never committed: ${uncovered.join(", ")}; ${counts}`})`);
}

// Suite-wide SHAPE coverage — the distinctions inside a family that the list above cannot see. See SHAPE_PROBES.
{
  const uncovered = SHAPE_PROBES.filter((p) => shapeScenarios.get(p.name) === 0).map((p) => p.name);
  const ok = uncovered.length === 0;
  if (!ok) failures++;
  const counts = SHAPE_PROBES.map((p) => `${p.name}=${shapeScenarios.get(p.name)}`).join(" ");
  console.log(`${ok ? "PASS" : "FAIL"}  every op SHAPE reached the oracles  (${ok ? counts : `never committed: ${uncovered.join(", ")}; ${counts}`})`);
}

// Mid-commit crash recovery (deterministic, no seed): the server accepts the commit but the ack is lost, then the
// client crashes + recovers and must reconcile idempotently (no duplicate commit).
{
  let result;
  try {
    result = await commitCrashScenario(bundle);
  } catch (e) {
    result = { problems: [`threw: ${e.message || e}`] };
  }
  const ok = result.problems.length === 0;
  if (!ok) failures++;
  console.log(`${ok ? "PASS" : "FAIL"}  mid-commit crash (ack lost) → idempotent recovery  (${ok ? "no duplicate commit; converged" : result.problems.join("; ")})`);
}

// Mid-commit crash for a NON-idempotent (bag) op: merge dedup can't help — exactly-once comes from the §14.3 token.
{
  let result;
  try {
    result = await commitCrashTokenScenario(bundle);
  } catch (e) {
    result = { problems: [`threw: ${e.message || e}`] };
  }
  const ok = result.problems.length === 0;
  if (!ok) failures++;
  console.log(`${ok ? "PASS" : "FAIL"}  mid-commit crash (bag add) → exactly-once via idempotency token  (${ok ? "no double-apply; converged" : result.problems.join("; ")})`);
}

// The containment invariants against hand-built states, because the torture workload cannot reach a violation of
// either — see containmentInvariantScenario for why that is deliberate rather than a gap in the generator.
{
  let result;
  try {
    result = containmentInvariantScenario();
  } catch (e) {
    result = { problems: [`threw: ${e.message || e}`] };
  }
  const ok = result.problems.length === 0;
  if (!ok) failures++;
  console.log(`${ok ? "PASS" : "FAIL"}  containment invariants decide the states the workload cannot reach  (${ok ? "clean forest accepted; two parents, a doubled listing, a cycle and a self-cycle all reported" : result.problems.join("; ")})`);
}

/**
 * Anti-vacuity floor on the scenario count.
 *
 * The suite-wide family assertion above already catches an *empty* spec list — no families committed, so it
 * fails — but it cannot see a run that quietly stopped soaking: the 19 base specs cover all eleven generated
 * families on their own, so a `--soak` that failed to take effect would report `19/19 scenarios converged ✓`
 * and exit 0.
 * Nobody reads the count on an unattended run.
 *
 * Keyed on the **command line**, not on `soak`: a floor written as `soak ? 59 : 19` reads the same flag the
 * defect corrupts and moves down with it, which is how the equivalent guard in the browser-storage tier failed its first
 * falsification. Compare what was asked for against what was built.
 */
/**
 * Anti-vacuity floor on the containment cycle, which is the whole reason the acyclicity check stopped being an
 * assertion. A cycle at a head is legal (soft conflict), so nothing fails when one appears — and a check that
 * can never fail needs something else to make it observable.
 *
 * <p>This is that something. It fails when NO head in the run held a cycle, which covers both ways the check
 * decays: the generator stops composing the pair, or `containmentAcyclic` stops recognising one.
 * `containmentAcyclic` could `return null` unconditionally and this is what notices.
 *
 * <p>Only on a `--soak` run: the base specs are a smaller, differently-seeded set and forcing a distribution
 * claim onto them would make this a flake rather than a floor.
 */
if (process.argv.includes("--soak")) {
  if (CONTAINMENT_OBSERVED.cyclicHeads === 0) {
    console.log("FAIL  no head in the run held a containment cycle, across "
      + `${CONTAINMENT_OBSERVED.containmentScenarios} containment scenario(s). Either the generator stopped `
      + "composing the two halves or containmentAcyclic stopped reporting one — and since a cycle is a soft "
      + "conflict that fails nothing, this floor is the only thing that can tell those apart from working.");
    failures++;
  } else {
    console.log(`PASS  containment cycles composed by concurrency and reported: `
      + `${CONTAINMENT_OBSERVED.cyclicHeads} of ${CONTAINMENT_OBSERVED.containmentScenarios} containment `
      + "scenario(s) ended on a cyclic head (a soft conflict, not a failure)");
  }
}

{
  const minimum = process.argv.includes("--soak") ? 79 : 29;
  if (specs.length < minimum) {
    console.log(`FAIL  only ${specs.length} scenarios were built, expected at least ${minimum}`
      + (process.argv.includes("--soak") ? " for a --soak run (the 40 soak specs may not have been added)" : ""));
    failures++;
  }
}

// The map publishes this tier's scenario count; this compares what was published with what was built. The
// floor above is a different claim -- it catches scenarios vanishing, never the document overstating them.
// Placed before the verdict so a run that converged but built the wrong number still fails: a green that
// reports the wrong size is the failure this whole mechanism exists for.
assertDeclaredCount(specs.length);
if (failures === 0) {
  console.log(
    `\nengine-soak harness: ${specs.length}/${specs.length} scenarios converged — ${specs.length} seeded runs of ` +
      "N WorkspaceHost actors over in-memory stores + the real transpiled engine, diverged then contended against one\n" +
      "shared in-memory server that validates every change package server-side (finding #1) — incl. adversarial\n" +
      "delete-vs-reference / double-delete, mid-edit crash + durable recovery, mid-commit (ack-lost) idempotent\n" +
      "recovery, and containment forests built and cascade-deleted under concurrency — drained to a single head, every\n" +
      "replica equal (semantic value equality) to the serial-replay head, referentially consistent, references unique,\n" +
      "singly-contained, with containment cycles counted and reported rather than forbidden (they are a SOFT\n" +
      "conflict server-side, so a cyclic head is legal; a run producing none fails the floor instead),\n" +
      "and the accepted history serial-replay- / reverse-cancellation- / INV-1- / algebra- / detector-sound\n" +
      `over a committed workload spanning ${GENERATED_FAMILIES.length} of the ${ENCODED_FAMILIES} operation families the\n` +
      "engine encodes (asserted, not assumed — `reparent` included since the shared grove fixture made\n" +
      "move-vs-move producible; the constant is named for the generator, not for the engine) ✓",
  );
} else {
  console.error(`\nengine-soak harness: ${failures}/${specs.length} scenarios FAILED (seed prints above for replay)`);
  process.exit(1);
}
