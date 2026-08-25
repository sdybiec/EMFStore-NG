# Tier-WA offline torture harness (browser client)

The browser analog of the Java offline torture harness's **Tier A**, run in Node. It is the first tier of the plan in
[`docs/design/spa-offline-torture-test-harness.md`](../../docs/design/spa-offline-torture-test-harness.md): the
deterministic, shrinkable correctness tier that tortures the **browser host loop and the real transpiled merge engine**
under concurrent divergence + rebase — without a browser, OPFS, IndexedDB, or the wire.

```bash
# Build the transpiled engine once (target/ is git-ignored):
mvn -q -Pweb-engine-mergecore -pl vellum-engine-mergecore package -DskipTests

node vellum-client-web/torture/wa-harness.mjs          # default seeds + specs (fast)
node vellum-client-web/torture/wa-harness.mjs --soak   # + a 30-seed soak
WA_DEBUG=1 node vellum-client-web/torture/wa-harness.mjs   # on a divergence, dump the differing element
```

## What it does

- **N actors, one shared server.** Each actor is the real `WorkspaceHost` offline loop (open → record → update →
  commit-with-rebase), mirroring `src/runtime/workspace-host.ts` as `run-parity-store.mjs` does, over an in-memory
  `WorkspaceStore` + `PendingLogStore`, driving the **real J2CL-transpiled `MergeCoreBundle`**. They sync against one
  shared in-memory server with genuine optimistic-commit / linear-version semantics (`headOf` / `getChanges` / a
  stale-base-rejecting `commit`), whose head is materialized by serial-replaying the accepted commits through the same
  engine.
- **Seeded logical scheduler.** A `mulberry32` PRNG (never `Math.random` / `Date`; fixed element ids; the transpiled
  engine keeps the Java `LinkedHashMap` order) produces a plan that, each round, **diverges** the actors (each records
  a seeded burst of edits offline) then **contends** their commits (first wins; the rest rebase and retry —
  `PreferLocalPolicy`). A bounded drain loop then reconciles everyone to one head.
- **Edit generator.** Abstract edit intents (set `title`, bump `count`, set the `link` single-reference, add to the
  `refs` multi-reference) realized against each actor's *live* state, so `oldValue` / index / uniqueness are faithful —
  a unique-reference add of an already-present target is a no-op, mirroring the producer skip.
- **Oracle.** After draining: every actor's project **converges** to the serial-replay head, with **referential
  integrity** (no reference names an absent element) and **reference uniqueness** (no multi-reference names a target
  twice).

Fully deterministic: a given seed produces identical output across runs, so a failure reproduces from its seed.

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

This first tier covers the clean op families (attribute, single-reference, unique multi-reference) that always apply and
converge — the spine: *seed → schedule → N actors over a shared server → convergence oracle*, driving the real browser
host loop and transpiled engine. Deliberately deferred (see the design note's build order): create/delete + the
adversarial delete-vs-reference corpus (needs server-side change-package validation to force client reconciliation),
crash/restart with durable recovery, the extra oracle layers (reverse-cancellation, INV-1, algebra axiom, detector
agreement), replay/shrink, and then the real-browser tiers **WB** (OPFS/IndexedDB/worker) and **WC** (multi-browser).
