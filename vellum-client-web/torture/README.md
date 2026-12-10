# Tier-WA offline torture harness (browser client)

> **Runs in CI on every pull request** (`.github/workflows/transpiled-engine.yml`), alongside the
> merge-parity gates it shares a substrate with: the `--soak` run (59 seeded scenarios, 36 s) and the
> `--selftest-shrink` self-test (1 s). It was gated on a person remembering until the cost was measured.

The browser analog of the Java offline torture harness's **Tier A**, run in Node. It is the first tier of the plan in
[`docs/design/spa-offline-torture-test-harness.md`](../../docs/design/spa-offline-torture-test-harness.md): the
deterministic, shrinkable correctness tier that tortures the **browser host loop and the real transpiled merge engine**
under concurrent divergence + rebase — without a browser, OPFS, IndexedDB, or the wire.

```bash
# Build the transpiled engine once (target/ is git-ignored):
mvn -q -Pweb-engine-mergecore -pl vellum-engine-mergecore package -DskipTests

node vellum-client-web/torture/wa-harness.mjs          # default seeds + specs (fast)
node vellum-client-web/torture/wa-harness.mjs --soak   # + a 40-spec soak (19 base + 40 = 59 scenarios)
node vellum-client-web/torture/wa-harness.mjs --selftest-shrink   # replay + delta-debug self-test
WA_DEBUG=1 node vellum-client-web/torture/wa-harness.mjs   # on a divergence, dump the differing element
```

## What it does

- **N actors, one shared server.** Each actor is the real `WorkspaceHost` offline loop (open → record → update →
  commit-with-rebase), mirroring `src/runtime/workspace-host.ts` as `run-parity-store.mjs` does, over an in-memory
  `WorkspaceStore` + `PendingLogStore`, driving the **real J2CL-transpiled `MergeCoreBundle`**. They sync against one
  shared in-memory server with genuine optimistic-commit / linear-version semantics (`headOf` / `getChanges` / a
  `commit` that rejects both a **stale base** *and* a **server-invalid change package** — finding #1), whose head is
  materialized by serial-replaying the accepted commits through the same engine. The package validation is a commit-time
  oracle: the server materializes what a package would produce at head and refuses it if that state would dangle a
  reference or duplicate a target, so a rejection means the *client* produced an invalid package — a well-behaved client
  (well-formed delete scrub + finding-#3 well-formed merge re-record) never does.
- **Seeded logical scheduler.** A `mulberry32` PRNG (never `Math.random` / `Date`; fixed element ids; the transpiled
  engine keeps the Java `LinkedHashMap` order) produces a plan that, each round, **diverges** the actors (each records
  a seeded burst of edits offline) then **contends** their commits (first wins; the rest rebase and retry —
  `PreferLocalPolicy`). A bounded drain loop then reconciles everyone to one head.
- **Edit generator.** Abstract edit intents realized against each actor's *live* state, so `oldValue` / index /
  uniqueness are faithful: set `title`, bump `count`, set the `link` single-reference, add to the `refs`
  multi-reference (a unique add of an already-present target is a no-op, mirroring the producer skip), and — in
  **adversarial** mode — reference and delete a shared pool of `victim-*` elements. A delete is **well-behaved**
  (`EcoreUtil.delete` / `ApiChangeRecorder.delete`): it scrubs every inbound reference the actor can see, then removes
  the element, so its own change package is dangling-free; the *concurrent* delete-vs-reference (another actor added the
  edge) and double-delete cases are the Merger's job on the next sync.
- **Chaos axes.** `crashProbability` fires a **crash mid-edit**: the actor's `WorkspaceHost` is discarded and rebuilt
  over the *same* durable stores, then reopened (replaying the pending log onto the snapshot); the recovered pending
  must equal what was durable pre-crash, and the actor must still converge. `victims > 0` turns on the adversarial pool.
- **Oracle.** After draining, a layered oracle mirroring the Java `ConvergenceOracle`. Structural checks on the head:
  every actor's project **converges** to the serial-replay head, with **referential integrity** (no reference names an
  absent element — the non-vacuous guard on the adversarial delete-vs-reference reconciliation) and **reference
  uniqueness** (no multi-reference names a target twice), plus the per-crash pending preservation. Then the **algebra /
  detector layers**, which drive the transpiled engine *directly* over the real ops the run produced — the accepted
  history (`getChanges("v0", head)`), via the bundle's `applyOps` / `reverseOps` / `conflictSeverity` primitives:
  - **Serial-replay reference** — a raw `applyOps` replay of the whole history onto genesis reproduces the same head the
    incremental `applyIncoming` replay reaches, so the two engine entry points agree and the replicas converge on the
    *right* state, not merely on *a* state.
  - **Reverse-cancellation** — apply the history forward, then its inverses back-to-front (`reverseOps` of the
    order-reversed history), and land back on genesis: the accepted history — merge commits included, since the merger
    re-records them well-formed — is cleanly invertible.
  - **INV-1 (no lost update)** — the accepted version chain is contiguous, single-parent, and strictly increasing.
  - **Algebra axiom** — `(o⁻¹)⁻¹ == o` per committed operation (the involution the merger's rerecord phase relies on).
  - **Detector self-agreement** — the conflict detector is symmetric, `conflictSeverity(a,b) == conflictSeverity(b,a)`,
    over a seed-fixed prefix of the committed ops (the check is O(n²); the pairwise `FineGrainedConflictStrategy` is the
    detector surface the bundle exposes).
  - **Well formed at every version** — each accepted version, replayed onto the one before, has referential integrity,
    unique references and map keys, a single container per element, at most one target in each single-valued reference
    (`link`), and the reference member `held` at most once per feature map (its operations carry `unique`).
    The counterpart of the Java `WellFormedness` check: an oracle that reads only the head cannot see a version that was
    broken and repaired later. Containment cycles stay observed, not asserted, as the head checks record.

Fully deterministic: a given seed produces identical output across runs, so a failure reproduces from its seed. Runs 19
default scenarios (clean convergence, deep divergence, high contention, adversarial, crash, adversarial+crash) plus a
`--soak` (clean + adversarial+crash at 5×8×5 scale).

## Replay + shrink (delta-debugging a failure)

A run is captured as its `spec` + generated `steps`, and a captured plan is **deterministically replayable**: replay
consumes no PRNG (the intents are already fixed in the steps) and the oracle is pure, so `runScenario(bundle, spec,
steps)` is a stable pass/fail predicate. On top of that predicate a classic **delta-debugger** (`ddmin`) removes steps
while the run still fails, converging on a **minimal reproducer** — itself a runnable regression fixture. This is the
design note's step-5 mechanism: a real failure in a non-deterministic browser tier (WB / WC) is shrunk by capturing its
seed + plan and replaying it here, in the deterministic WA tier.

`--selftest-shrink` validates the machinery end-to-end without waiting for a real regression: it injects a known
finding-#1 fault (`faultMode: "orphan-ref"` — a reference edit that points at a non-existent element, which the
rejecting server must refuse), sweeps seeds for the first failing plan, shrinks it, and asserts the minimal plan (a)
still fails, (b) is far smaller than the full plan, and (c) is deterministic (two shrinks agree). A ~70-step plan
reduces to a **single** orphan-reference edit.

## A note on the convergence check — semantic, not byte, equality

Convergence is asserted as **semantic value equality**, exactly as the Java oracle's `InMemoryProject.equals` is — not
byte-for-byte JSON. The wire model's feature-keyed maps (`attributes` / `references` / `maps` / …) are **unordered**, so
their key *insertion* order is legitimately apply-order-dependent: an actor that applied ops in one interleaving and the
serial replay that applied them in version order can serialize the same element's `references` map as `{link,refs}` vs
`{refs,link}` — identical models, different bytes. The oracle normalizes that away (recursively sorts object keys, and
treats the `elements` array as an identity set) **while preserving value-array order** — an ordered multi-reference /
multi-attribute *list* is semantic, so a genuine ordering divergence still fails. (This mirrors why the merge-algebra
parity gate, which *does* compare bytes, only holds because its fixtures don't exercise cross-order feature insertion.)

## Scope and what's next

Covered: the clean op families (attribute, single-reference, unique multi-reference), the **adversarial**
delete-vs-reference + double-delete corpus (well-behaved scrub-then-delete + the Merger's concurrent reconciliation),
**crash/restart with durable recovery**, and the **full layered oracle** (convergence + referential integrity +
reference uniqueness + serial-replay + reverse-cancellation + INV-1 + algebra axiom + detector self-agreement) — the
spine *seed → schedule → N actors over a shared server → layered oracle*, driving the real browser host loop and
transpiled engine, all deterministic. The three engine primitives the algebra/detector layers need
(`applyOps` / `reverseOps` / `conflictSeverity`) are exposed on the `@JsType` `MergeCoreBundle`, so those checks run the
*same* server-validated operation algebra and conflict detector, transpiled to JS. The **rejecting server** enforces
finding-#1 change-package validation on every commit, so the referential-integrity guarantee holds *at each commit*, not
only at the converged head. And **replay + shrink** makes a failure minimizable — a captured plan replays
deterministically and a delta-debugger reduces it to a minimal reproducer (self-tested via a planted fault).

Two dedicated **mid-commit crash** scenarios cover the crash window the edit-time crash axis does not: the server
**accepts** the commit but the ack is lost before the client records it (tab reload / worker death / dropped connection
mid-RPC). On reopen the durable pending still sits at the old base while the server head has already advanced by that
very commit, so recovery must be **exactly-once**.

- **Merge-elision path (idempotent op).** For an attribute set, reconciling recognizes the pending is already in head
  and converges *without* re-committing. The version-count oracle catches a non-idempotent client directly (a spurious
  second version). Building this surfaced a real engine gap — the merge's rerecord left a single-valued *no-op*
  (`old == new`) in the merged pending, which then re-committed as a redundant empty version — now fixed by extending the
  normalizer's no-op elision (already covering double-removes and set-union adds) to attribute / single-reference / map
  ops. One parity golden's `mergedPending` shrank to `[]`; the fix ships in the shared merge core, so desktop/CLI gain
  the same recovery.
- **Idempotency-token path (non-idempotent op).** A **bag** (non-unique) multi-valued add cannot be deduped by the
  algebra — re-applying it legitimately appends the value again (correct for two *different* actors). Exactly-once here
  comes only from the durable **commit token** (spec §14.3): the client's recovery re-commits with the same token, and
  the server dedups it (checking the token before the base). The mirror server + host model the token lifecycle
  (mint write-ahead / reuse across the crash / clear on confirm), so this proves the client's token loop deterministically
  — the counterpart to the live-E2E HTTP proof. Recovery must **commit first** (not update first), so the token dedups
  before any local re-merge could double-apply the value; the oracle checks the bag holds the value exactly once.

Deliberately deferred (the design note's build order): the real-browser tiers **WB** (OPFS / IndexedDB / worker) and
**WC** (multi-browser), whose non-deterministic soak failures shrink back here by capturing seed + plan.
