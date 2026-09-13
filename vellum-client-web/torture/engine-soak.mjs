/**
 * the engine-soak tier offline torture harness (design note: docs/design/spa-offline-torture-test-harness.md).
 *
 * The browser analog of the Java harness's Tier A, run in Node: N `WorkspaceHost` actors — each the real browser
 * offline-first loop (open → record → update → commit with rebase) over an in-memory `WorkspaceStore` +
 * `PendingLogStore`, driving the **real J2CL-transpiled merge engine** — sync against **one shared in-memory server**
 * with real optimistic-commit / version semantics. A seeded logical scheduler diverges the actors then contends their
 * commits; a drain loop reconciles everyone to one head; the oracle asserts convergence.
 *
 * It is fully deterministic (a seeded PRNG; no `Math.random` / `Date`; fixed element ids; the transpiled engine keeps
 * the Java `LinkedHashMap` iteration order), so a failure reproduces from its seed. This is the shrinkable correctness
 * tier the design note recommends building first — it tortures the *browser host loop and the transpiled engine* over
 * concurrent divergence + rebase, without a browser, OPFS, IndexedDB, or the wire.
 *
 *   node vellum-client-web/torture/engine-soak.mjs            # default seeds + specs
 *   node vellum-client-web/torture/engine-soak.mjs --soak     # gated larger soak
 */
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
  return { elements };
}
const elementIds = (spec) => Array.from({ length: spec.elements }, (_, i) => `e${i}`);
const victimIds = (spec) => Array.from({ length: spec.victims ?? 0 }, (_, i) => `victim-${i}`);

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
  async function flush(baseVersion) {
    await store.writeSnapshot(slot, enc.encode(session.baseProject()));
    pendingLog.clear();
    for (const op of JSON.parse(session.pending())) pendingLog.append(enc.encode(JSON.stringify(op)));
    pendingLog.writeHeader(header(baseVersion));
  }
  return {
    async open(initialBase, initialVersion = "v0") {
      const snapshot = await store.readSnapshot(slot);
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

function genIntent(rng, spec, counters) {
  const ids = elementIds(spec);
  const element = pick(rng, ids);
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
    // Feature-map add, appended at the end, holding a **datatype** entry rather than a reference.
    //
    // The reference-valued variant is deliberately not generated here. `deleteVictim` below scrubs inbound edges by
    // walking `references` only, so a feature-map entry pointing at a victim would outlive it and trip the
    // referential-integrity oracle -- which would be a finding about the delete scrub, not about feature-map
    // convergence, and mixing the two would make whichever failed impossible to attribute. Datatype entries keep
    // this widening about the family; the ref-valued interaction is a separate question, recorded in the ledger.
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
  if (intent.kind === "deleteVictim") {
    const victim = project.elements.find((e) => e.id === intent.target);
    if (!victim) return []; // already gone locally
    // A well-behaved delete (EcoreUtil.delete / ApiChangeRecorder.delete): scrub every inbound edge the actor can
    // see, then remove the element — so the committed change package is dangling-free. The concurrent cases
    // (delete-vs-reference where another actor added the edge, and double-delete) are the Merger's job.
    //
    // "Every inbound edge" includes feature-map entries, which the Java scrub omitted until it was fixed, and
    // KEYED MAP entries, which this scrub omitted until the generator learned to create them. The old comment
    // said keyed maps went unscrubbed only because nothing produced one, that a scrub for an edge kind nothing
    // creates would be unfalsifiable code, and that a future generator producing them would "fail loudly rather
    // than pass silently". The generator now produces them — adversarial `mapPut` writes a victim-valued entry,
    // keyed on the victim so a later put cannot quietly replace it — so the promise stopped being a promise.
    //
    // IT WAS NEARLY THROWN AWAY ON A MEASUREMENT, AND THAT IS THE PART WORTH KEEPING. The scrub was written, and
    // then the 19 base scenarios were run with it and without it:
    //
    //   ref-valued map entries in committed packages          14
    //   deletes committed against a head already holding one   9
    //   committed states that dangled through a map            0   (with the scrub AND without it)
    //
    // Zero either way reads as unfalsifiable code, so it was removed — and the removal held for exactly as long
    // as it took to run `--soak`, where three of the forty extra scenarios died on
    // `server rejected an invalid change package (e0.index map value references absent victim-0)`. The scrub is
    // load-bearing; the base workload simply never reaches the interleaving that needs it, because what clears
    // the edge in the easy cases is the MERGE path (a rebased package carries the `map … newValue: null` the
    // merger re-recorded) and the soak's longer divergences produce deletes that never take that path.
    //
    // A MEASUREMENT OVER A WORKLOAD IS A CLAIM ABOUT THAT WORKLOAD. "Removing it changed no outcome" was true of
    // the 19 base scenarios and false of the suite, and the two are indistinguishable from inside the smaller
    // run. The wider workload is what tells them apart, which is the whole reason `--soak` exists.
    //
    // One thing the base run did establish, and it is independent of the above: raw `applyOps` of a bare
    // `createDelete` does NOT remove an inbound keyed-map edge — measured directly against the bundle — so the
    // client is genuinely responsible for this scrub, and the server-side referential-integrity check (which
    // covers map values and map keys) is what catches a client that shirks it. That check is what turned this
    // from a silent corruption into three named failures.
    const ops = [];
    for (const src of project.elements) {
      if (src.id === victim.id) continue;
      for (const [feature, targets] of Object.entries(src.references ?? {})) {
        if (feature === "link") {
          if (targets[0] === victim.id) ops.push({ op: "singleRef", element: src.id, feature, bidirectional: false, opposite: null, oldValue: victim.id, newValue: null });
        } else {
          let idx;
          while ((idx = (src.references[feature] ?? targets).indexOf(victim.id)) >= 0 && !ops.some((o) => o.element === src.id && o.feature === feature && o.index === idx)) {
            ops.push({ op: "multiRef", element: src.id, feature, bidirectional: false, opposite: null, isAdd: false, index: idx, values: [victim.id], unique: true });
            break; // one occurrence (references are unique)
          }
        }
      }
    }
    for (const src of project.elements) {
      if (src.id === victim.id) continue;
      for (const [feature, entries] of Object.entries(src.featureMaps ?? {})) {
        // Descending: a featureMap remove records its index, and removing a lower one first shifts the rest.
        for (let i = (entries ?? []).length - 1; i >= 0; i--) {
          const entry = entries[i];
          if (entry?.value?.ref === victim.id) {
            ops.push({ op: "featureMap", element: src.id, feature, isAdd: false, index: i, entryFeature: entry.feature, entryValue: entry.value });
          }
        }
      }
    }
    for (const src of project.elements) {
      if (src.id === victim.id) continue;
      for (const [feature, entries] of Object.entries(src.maps ?? {})) {
        for (const entry of entries ?? []) {
          // A keyed map holds an edge in its VALUE and can hold one in its KEY, and BOTH are scrubbed here. The
          // key case was added when the generator learned to produce element-valued keys; removing an entry by
          // key is the same operation either way — put `null` at that key — so the two branches differ only in
          // what they match on.
          const valueEdge = entry?.value?.ref === victim.id;
          const keyEdge = entry?.key?.k === "ref" && entry.key.v === victim.id;
          if (valueEdge || keyEdge) {
            ops.push({ op: "map", element: src.id, feature, key: entry.key, oldValue: entry.value, newValue: null });
          }
        }
      }
    }
    ops.push({ op: "createDelete", isDelete: true, elements: [victim] });
    return ops;
  }
  return [];
}

// ---- the logical scheduler: a seeded plan of actor steps (diverge, then contend) -----------------------------------
function plan(spec, rng, counters) {
  const steps = [];
  for (let r = 0; r < spec.rounds; r++) {
    const order = shuffle(rng, Array.from({ length: spec.actors }, (_, i) => i));
    for (const a of order) {
      const n = 1 + Math.floor(rng() * spec.editsMax);
      for (let k = 0; k < n; k++) {
        steps.push({ actor: a, kind: "edit", intent: genIntent(rng, spec, counters) });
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
 * The operation families **this harness's generator emits** — now all eleven `WireCodec` encodes. Every oracle here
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
 */
const GENERATED_FAMILIES = [
  "attribute", "composite", "createDelete", "featureMap", "map",
  "moveAttr", "moveFeatureMap", "moveRef", "multiAttr", "multiRef", "singleRef",
];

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
  const counters = { title: 0, tag: 0, content: 0, mapKey: 0, mapValue: 0, composite: 0 };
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
if (soak) {
  for (let seed = 1000; seed < 1020; seed++) specs.push({ ...base, actors: 5, rounds: 8, editsMax: 5, elements: 6, seed, name: `soak seed=${seed}` });
  for (let seed = 2000; seed < 2020; seed++) specs.push({ ...adv, crashProbability: 0.3, actors: 5, rounds: 8, editsMax: 5, seed, name: `soak-adversarial+crash seed=${seed}` });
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
  const missed = GENERATED_FAMILIES.filter((f) => !(result.families ?? []).includes(f) && !(f === "createDelete" && !spec.victims));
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
{
  const minimum = process.argv.includes("--soak") ? 59 : 19;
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
      "delete-vs-reference / double-delete, mid-edit crash + durable recovery, and mid-commit (ack-lost) idempotent\n" +
      "recovery — drained to a single head, every\n" +
      "replica equal (semantic value equality) to the serial-replay head, referentially consistent, references unique,\n" +
      "and the accepted history serial-replay- / reverse-cancellation- / INV-1- / algebra- / detector-sound\n" +
      `over a committed workload spanning all ${GENERATED_FAMILIES.length} operation families the engine encodes\n` +
      "(asserted, not assumed — and the constant is named for the generator, not for the engine) ✓",
  );
} else {
  console.error(`\nengine-soak harness: ${failures}/${specs.length} scenarios FAILED (seed prints above for replay)`);
  process.exit(1);
}
