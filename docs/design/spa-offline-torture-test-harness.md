# Torturing the SPA client — applying the offline harness to the browser tier

**Status:** design note + **all three browser tiers built.** the engine-soak tier (Node, deterministic) is green, and so are
**the browser-storage tier** (`e2e/run-browser-storage.mjs` — N actors in isolated Chromium contexts over real OPFS / IndexedDB / workers /
Web Locks against a live server) and **the multi-process tier** (`e2e/run-multi-process.mjs` — each user in a *separate* Chromium process,
sharing nothing but the server). Both cite this note's build order as what they implement. §Prototype status and
the build order below describe engine-soak only and still speak of browser-storage/multi-process in the future tense; they are the plan as
written, not the current state. This records the options and considerations for
applying the Java [offline multi-user torture / stress harness](offline-torture-test-harness.md) to the **browser (SPA)
client tier** of [ADR 0015](../adr/0015-vellum-in-the-browser-offline-first-spas.md), written against the shape the Java
harness already has. The recommended first tier is **built** — see [§Prototype status](#prototype-status).

**Related:** [offline-torture-test-harness.md](offline-torture-test-harness.md) (the Java harness this reuses),
[ADR 0015](../adr/0015-vellum-in-the-browser-offline-first-spas.md) (the browser client tier being tortured),
[emfstore-test-harvest.md](emfstore-test-harvest.md) (the difficulty corpus both seed from). The master spec §8
(conflict) / §9 (merge) state the axioms the oracle checks.

---

## The one fact that reframes the whole exercise

The SPA's merge / conflict / algebra engine **is** the Java engine. `Merger`, `ProjectSpace`, and
`SynchronizationController` are transpiled by J2CL into
[`vellum-engine-mergecore`](../../vellum-engine-mergecore/), and the merge-algebra **parity gate** proves the transpiled
engine reproduces the server-validated Java `Merger` — 20 golden fixtures through every runtime layer
(bare bundle, main↔worker RPC under the write lock, the stateful session loop, the async-store host), by value on all
five and **by text on the first**; this said *byte-for-byte* of all of them, which
[the browser digest](the-browser-digest.md) §6 showed was never enforced. The Java torture
harness tortures exactly those classes.

So *"apply the torture tests to the SPA"* is **not** re-deriving merge correctness in the browser — that would mostly
re-test J2CL fidelity, which the parity gate already covers. It is torturing everything **wrapped around** the shared
engine that the Java harness cannot reach:

- async persistence — **IndexedDB** base-state snapshots + the **OPFS synchronous-access-handle** pending log (vs. the
  Java in-memory / file stores);
- the **Web Worker** RPC boundary + **Web Locks** (`vellum:writer:{workspaceId}` — one writer per workspace across tabs);
- the [`WorkspaceHost`](../../vellum-client-web/src/runtime/workspace-host.ts) orchestration (`open` → `record` →
  `update` → `commit` around the async stores, and the **crash-recovery reopen** that replays the OPFS pending log onto
  the snapshot);
- the `fetch` transport — the NDJSON `commit-stream` path, stream tickets, CORS;
- crash / recovery realized as **worker termination / tab reload**, and **multi-tab** contention — the browser's real
  "concurrency on one machine."

**Corollary — the oracle is reusable, best deployed as a *differential*.** Convergence, serial-replay, referential
integrity, reference-uniqueness, reverse-cancellation, INV-1, the algebra axiom, and detector self-agreement are all
properties of the merge algebra and the (identical) server. The strongest browser oracle runs the *same seeded workload*
through the Java Tier-A harness **and** through the browser substrate, and asserts both reach a byte-identical converged
wire state. Because the engine is transpile-identical and the server is the same, **any divergence is a browser-substrate
bug** — exactly the new surface. That is "parity, at torture scale, through the real browser substrate."

---

## What is already in place

- **The parity harnesses** (`vellum-engine-mergecore/parity/run-parity*.mjs`) replay the Java-generated goldens through
  the transpiled engine at every layer — 19/19. The corpus "can be broadened further from the randomized torture
  regressions as needed" (ADR 0015, slice 6): that hook is the cheapest browser torture tier (W0 below).
- **The live E2E** (`vellum-client-web/e2e/run-live-loop.mjs`) is a **one-actor the browser-storage tier skeleton**: the transpiled engine
  in a real Web Worker over real OPFS + IndexedDB, sharing / checking out / committing (buffered **and** forced NDJSON
  `commit-stream`) against a live `vellum-server`, and recovering an uncommitted edit across a worker restart — 12/12
  checks in headless Chromium. **Scaling it to N actors is done** — that is `e2e/run-browser-storage.mjs`.
- **The browser actor surface already exists.** [`WorkspaceFacade`](../../vellum-client-web/src/runtime/facade.ts) is a
  ready-made `ClientActor` equivalent: `edit([ops])` takes the exact `WireCodec.encodeOp` neutral op shape the Java
  neutral recorder emits (the E2E's `titleOp` *is* that shape), and `commit` / `update` / `sync` / `conflicts` /
  `resolve` plus the `project()` / `pending()` / `baseVersion()` reads give the oracle everything it needs.
- **In-memory stores for a deterministic tier.** `MemoryWorkspaceStore` + `MemoryPendingLogStore` back a Node-hosted
  actor with no OPFS / IndexedDB, exactly as the `WorkspaceHost` unit tests already run.

---

## Option 1 — the substrate (the biggest choice)

Browser tiers analogous to the Java harness's A–D. Run the *same scenario* against each.

| Tier | Substrate | New-to-SPA surface it exercises | Cost / determinism |
|---|---|---|---|
| **W0 — corpus extension** | feed Java-torture-generated fixtures through the transpiled bundle (the existing parity harnesses) | J2CL emulation (`Instant` / `UUID` / `CopyOnWriteArrayList` / `java.io` `…web.emu`) under adversarial op mixes | fully deterministic, Node — **exists today, just needs more fixtures** |
| **engine-soak — Node host** | N `WorkspaceHost` actors over `MemoryWorkspaceStore` + `MemoryPendingLogStore` + a fake in-memory `SyncEndpoint`; the **real transpiled engine** underneath | the TS orchestration: reopen / recover, store-flush ordering, the RPC protocol, single-flight update | fastest, deterministic — **the default engine, the Tier-A analog** |
| **browser-storage — real browser** | Chromium + real **OPFS** + **IndexedDB** + real **Worker** / **Web Locks** + `fetch`, one live server | OPFS torn-tail framing, IndexedDB txn ordering, worker-restart recovery, the single-writer lock | real I/O, async-flaky → **soak** (Tier-C analog) |
| **multi-process — multi-browser fleet** | many browser contexts / tabs against one `vellum-server` — the true multi-user SPA case | genuine client-side divergence + reconciliation over the wire, across independent browsers | slowest → **gated soak** (Tier-D analog) |

> **Note.** Unlike the Java Tier D (a JDBC fleet of *servers*), the SPA's real distribution is **client-side**: many
> browsers diverging offline and reconciling against one server. That is the SPA's actual production scenario, so the multi-process tier
> is the highest-fidelity tier even though the server stays single-node.

## Option 2 — how the harness drives edits

No EMF runtime in the browser, so the **neutral edit-intent stream** is the only driver — and it is already wired:
`WorkspaceFacade.edit([ops])` consumes the same neutral wire ops the Java `ApiChangeRecorder` produces. The Java
harness's neutral-vs-EMF differential does not apply; a **stronger** differential replaces it:

- **Java neutral driver vs the transpiled browser engine, on the same intents** — i.e. the parity relationship, run at
  torture scale over whole *schedules* rather than single merges.

**Design move — share the workload, not the harness.** The Java `EditGenerator` / `ScenarioSpec` already emits a
seed-deterministic stream of neutral ops, and `MergeParityFixturesTest` already serializes generated ops as `WireCodec`
JSON. Extend that to emit the **whole plan** (per-actor intent streams + the interleaving schedule) as JSON; drive the
browser actors from that same JSON. The browser harness then *literally* replays the Java torture plan through the
browser substrate and grades it against the Java-computed reference state. This is the single highest-leverage decision:
it makes "the same torture tests" a shared artifact rather than a reimplementation, and it turns every browser failure
into a substrate finding with a Java-side reproduction already in hand.

## Option 3 — concurrency & interleaving

- **3a. Logical scheduler (primary).** Transfers directly: one main thread `await`s each actor step (edit / commit /
  update / go-offline / reconnect / crash) in a seeded order. Deterministic, replayable, shrinkable — where correctness
  bugs are found and reproduced. Drive every time-like input by hand (Option 5).
- **3b. Real contention (opt-in) — and here the browser *diverges* from Java.** The genuine races are not a thread
  `CyclicBarrier`; they are:
  - **multi-tab / multi-worker within one browser**, contending on the **Web Lock** (`vellum:writer:{workspaceId}`) and
    the shared OPFS handle + IndexedDB — a concurrency surface with **no Java analog**, and the one most worth an
    adversarial scenario (single-writer invariant, no torn OPFS append, no lost snapshot);
  - **multi-browser against the server** (the multi-process tier), the analog of the Java barrier but with browsers as the racing
    agents.
  A round barrier maps to `Promise.all` of N actor rounds (Node) or a coordinated worker-message barrier (browser).

## Option 4 — the oracle

Reuse the Java oracle logic; the JS reads already exist. Layer:

- **Convergence (headline).** Each drained actor's `facade.project()` (the wire `{ elements: [...] }`) must deep-equal a
  fresh `checkout(head)`. The parity runner's `jsonEqual` is the value-equality primitive.
- **Serial-replay reference.** Replay the accepted `getChanges(base → head)` through the transpiled engine and compare —
  the replicas agree on the *right* state, not merely *a* state.
- **Referential integrity / reference uniqueness / reverse-cancellation / INV-1 / algebra axiom / detector agreement.**
  All properties of the algebra + server, unchanged; assert them the same way, reading each actor's wire state.
- **The differential (strongest).** Byte-identical converged state between the Java Tier-A run and the browser run on the
  same seed → a browser-substrate bug, isolated from merge logic.

**New browser-only invariants to add:**

- **Crash-recovery pending equality** — after a worker `terminate()` / tab reload mid-edit, the recovered workspace's
  `pending()` equals the pre-crash pending (the E2E checks a 1-op version; torture scales it to deep divergence).
- **Single-writer across tabs** — no two tabs commit concurrently onto one workspace; the Web Lock holds under a
  multi-tab barrier.
- **OPFS pending-log integrity** — the length-prefixed, torn-tail-safe framing survives a crash mid-append (the
  `OpfsPendingLogStore` guarantee), so recovery never replays a half-written record.

## Option 5 — determinism & reproducibility (harder here, and the make-or-break)

Everything the Java doc injects is *ambient* in the browser, so the discipline is stricter:

- **Identity** — `crypto.randomUUID()` backs correlation ids and any element-id creation. Supply `ModelElementId`s from
  the scenario (the neutral recorder allows it) and never let the ambient UUID into the converged-state comparison.
- **Time / LWW** — supply `LogMessage` timestamps from the scenario, never `Date.now()`.
- **Async completion ordering** — IndexedDB / OPFS / `fetch` / worker `postMessage` completion is genuinely
  non-deterministic. The logical scheduler serializes by `await`ing each step; real-store / real-worker tiers are
  inherently non-deterministic.
- **Iteration order** — the transpiled engine keeps the Java `LinkedHashMap`-backed structures; JS `Map`/object
  insertion order is stable, but watch for stray unordered structures in *harness* code.

**The load-bearing consequence:** a fully deterministic, **shrinkable** correctness tier must be **Node + Memory stores +
a synchronous fake `SyncEndpoint` (the engine-soak tier)**. The moment the harness touches real OPFS / IndexedDB / workers / `fetch`
(browser-storage / multi-process), it is a **soak**, exactly as the Java doc gates Tier C / 3b. The Java doc's cautionary tale (the
`PresenceOverJettyTest` timeout) applies doubly in a browser: keep the correctness engine off wall-clocks; confine timing
to the opt-in real-substrate tiers.

## Option 6 — the configurability surface

The Java `ScenarioSpec` knobs transfer (client count, rounds, op-type weights, model size, merge/feature policy,
P(offline), P(crash), seed). Add browser knobs: **store backend** (memory / OPFS / IndexedDB), **worker vs `loopback`**
main-thread engine, **tab count**, **`commit-stream` threshold** (force the NDJSON path), and **crash mode** (worker
terminate / tab reload / OPFS-handle loss).

---

## Recommended shape & build order

1. **Share the workload (Option 2).** Emit the Java `ScenarioSpec` plan (per-actor intents + schedule) as JSON;
   the browser harness replays it and grades against the Java reference. Highest leverage — one artifact, two
   substrates, and shrinking stays on the Java side.
2. **the engine-soak tier first** — N `WorkspaceHost` actors in Node over Memory stores + a fake endpoint + the logical scheduler +
   the differential-vs-Java oracle. Deterministic, fast, CI-friendly; the highest bug-yield-per-line for browser **host**
   code (a bad reopen, a lost pending op, a store-flush ordering slip).
3. ~~**Then the browser-storage tier**~~ — **built** (`e2e/run-browser-storage.mjs`): the live E2E scaled to N actors over real OPFS /
   IndexedDB / workers with worker-restart crash; the browser-substrate soak, gated, carrying the browser-only
   invariants that need real stores (the multi-tab single-writer lock among them).
4. ~~**Then the multi-process tier**~~ — **built** (`e2e/run-multi-process.mjs`): each user in its own Chromium process against one live
   server, sharing nothing else — genuine OS-level concurrency, slowest, gated.
5. **Keep shrinking in engine-soak / Java.** A failing browser-storage / multi-process soak can't easily persist-and-shrink in-process; capture its seed +
   plan JSON and re-run the *same plan* in the engine-soak tier (or the Java harness) to shrink deterministically. The shared-workload
   design (step 1) is what makes this work.

**Build order rationale (mirrors the Java doc):** start where bug-yield-per-line is highest and determinism is free
(engine-soak + logical scheduler + differential oracle), then layer in the genuinely browser-specific chaos (real stores, worker
restart, multi-tab locks) as gated soak tiers.

## Considerations / caveats specific to the SPA

- **Redundancy with the Java harness + parity gate.** The merge algebra is transpile-identical and parity-covered; do
  **not** re-torture it in the browser. Scope the browser harness to the *new* surface — async persistence, the
  worker / Web-Lock boundary, crash-across-reload, the `fetch` transport — and reuse the merge oracle only as a
  differential.
- **The determinism ceiling.** A real-browser tier is inherently a soak; the shrinkable correctness loop lives in Node
  over Memory stores. Do not try to make browser-storage / multi-process deterministic.
- **Multi-tab is the new concurrency.** Web Lock single-writer + shared OPFS / IndexedDB has no Java analog and deserves
  its own adversarial scenario (two tabs, one workspace, racing commits + a mid-commit tab reload).
- **The transpile itself is a fuzz target.** A torture-scale op mix run through both engines fuzzes the J2CL emulation
  layer under adversarial input — a browser-tier concern the Java harness alone cannot cover. Cheapest realization is
  Tier W0: broaden the parity corpus with torture-harvested fixtures.
- **Cost / CI.** Gate browser-storage / multi-process behind an env flag (the analog of `-Dvellum.torture=true`), out of the fast path; one small
  always-on browser-storage case keeps the real-browser path in the normal suite, exactly as the Java doc keeps one always-on
  Tier-C case.
- **Correctness ≠ performance.** As in the Java doc, keep a correctness-under-chaos harness separate from any
  throughput/latency benchmark; they answer different questions and want different gating.

## Concrete per-actor wiring (the engine-soak tier sketch)

```ts
// One actor = a WorkspaceHost over in-memory browser stores + a fake in-memory SyncEndpoint (all real TS runtime).
const store   = new MemoryWorkspaceStore();
const pending = new MemoryPendingLogStore();
const host    = new WorkspaceHost({
  projectId, branch, author: `actor-${i}`,
  store, pendingLog: pending,
  endpoint: sharedFakeEndpoint,          // one in-memory server shared by all actors (the Tier-A analog)
  engine: openWorkspaceSession(bundle),  // the real transpiled merge core
});
await host.checkout();                   // or open(base) from the shared seed

// A scheduler step realizes one seeded edit-intent, or a commit/update/crash:
await host.record(intent.ops);           // neutral WireCodec ops, identical to the Java recorder's output
await host.commit(message);              // rebase-on-REJECTED loop lives in the host, as in the Java ClientActor
// crash: discard `host`, rebuild from `store` + `pending` (replays the durable log) and assert pending() is preserved.
```

The **only** things that change across tiers are *where the actor's snapshots/log live* (Memory → OPFS+IndexedDB) and
*which server it talks to* (fake in-memory → real `fetch` `RepositoryEndpoint` → live `vellum-server`) — the actor
loop, the intents, and the oracle are tier-agnostic, exactly as the Java `Backend` seam makes them.

## Prototype status

**the engine-soak tier is built and green** at [`vellum-client-web/torture/`](../../vellum-client-web/torture/) (see its
[README](../../vellum-client-web/torture/README.md)) — the spine of the recommended shape, ~300 lines of self-contained
Node ESM that loads the real transpiled `MergeCoreBundle`:

- **Shared in-memory server** — a linear version chain with real optimistic-commit semantics: `headOf` / `getChanges`
  (the ops a client rebases against) / a **stale-base-rejecting** `commit`, with head materialized by serial-replaying
  the accepted commits through the same engine.
- **N `WorkspaceHost` actors** — the real browser offline loop (open → record → update → **commit-with-rebase**, the
  Java `ClientActor`'s `PreferLocalPolicy`-on-REJECTED loop) over in-memory `WorkspaceStore` + `PendingLogStore`,
  mirroring `src/runtime/workspace-host.ts` as `run-parity-store.mjs` does, driving the transpiled engine.
- **Seeded logical scheduler + edit generator** — a `mulberry32` PRNG (no `Math.random` / `Date`; fixed ids; the
  transpiled `LinkedHashMap` order) diverges the actors (a seeded burst of offline edits each round) then contends their
  commits; edit intents (title / count / single-ref / unique multi-ref) are realized against each actor's *live* state
  so `oldValue` / index / uniqueness are faithful.
- **Oracle** — after a bounded drain to one head, every actor **converges** to the serial-replay head, referentially
  consistent, references unique. Runs across 8 default scenarios + a `--soak` (30 seeds × 5 actors × 8 rounds), all
  green, and **deterministic** (identical output across runs → a failure reproduces from its seed).

**Finding surfaced while building it — convergence is *semantic*, not byte, equality.** The first oracle compared wire
JSON byte-for-byte and flagged "divergences" that were identical models serializing an *unordered* feature map's keys in
a different order (`{link,refs}` vs `{refs,link}`) — because an actor applies ops in one interleaving and the serial
replay applies them in version order. Map-key order is not semantic; the Java oracle already compares by
`InMemoryProject.equals` (value equality), and the fix aligns the browser oracle with it (recursively sort object keys,
treat `elements` as an identity set) **while preserving value-array order**, so a genuine ordered-list divergence still
fails. The corollary is a real note about the wire format: the merge-algebra parity gate compares bytes and only holds
because its fixtures don't exercise cross-order feature insertion — a latent brittleness to keep in mind as that corpus
grows.

What this locks in is the engine-soak spine — *seed → schedule → N host actors over a shared in-memory server → convergence
oracle*, driving the real browser host loop and the transpiled engine under concurrent divergence + rebase, all
deterministic and fast — now with **two chaos axes added**:

- **Adversarial delete-vs-reference + double-delete.** A shared pool of `victim-*` elements that actors both reference
  and delete; a delete is **well-behaved** (scrub every inbound reference the actor can see, then remove the element —
  `EcoreUtil.delete` / `ApiChangeRecorder.delete`), so its own change package is dangling-free, while the concurrent
  cases (another actor added the edge; both deleted) are the Merger's job on sync. The oracle's referential-integrity
  check at head is the non-vacuous guard — a missed reconciliation shows as a dangling reference.
- **Crash / restart with durable recovery.** `crashProbability` discards an actor's `WorkspaceHost` mid-edit and rebuilds
  it over the *same* durable stores (reopen replays the pending log onto the snapshot); the recovered pending must equal
  the pre-crash pending, and the actor must still converge.

…and now the **full layered oracle**, mirroring the Java `ConvergenceOracle` — the structural checks (convergence,
referential integrity, reference uniqueness) plus the **algebra / detector layers**, which drive the transpiled engine
*directly* over the **real ops the run produced** (the accepted history, `getChanges("v0", head)`). These need three
op-level primitives that the merge core did not previously expose to JS; the `@JsType` `MergeCoreBundle` now exports
them, so each check runs the *same* server-validated algebra and detector, transpiled:

- **`applyOps(baseJson, opsJson)`** — apply a sequence of ops to a project (`AbstractOperation.apply` in order).
- **`reverseOps(opsJson)`** — invert each op in place (`AbstractOperation.reverse`), the caller reversing list order to
  apply back-to-front.
- **`conflictSeverity(aJson, bJson)`** — the pairwise `FineGrainedConflictStrategy` severity, by name.

On top of them the oracle asserts: **serial-replay reference** (a raw `applyOps` replay of the history reproduces the
`applyIncoming` head — the two engine entry points agree); **reverse-cancellation** (history forward, inverses
back-to-front, lands on genesis — cleanly invertible, merge commits included); **INV-1** (the accepted version chain is
contiguous / single-parent / strictly increasing); the **algebra axiom** `(o⁻¹)⁻¹ == o` per committed op; and
**detector self-agreement** (`conflictSeverity` is symmetric over a seed-fixed prefix of the committed ops).

…and a **rejecting server** enforcing finding-#1 **change-package validation** on every commit. The shared server no
longer only rejects a stale base: it materializes what each package would produce at head (`applyOps`) and refuses to
linearize it if that state would dangle a reference or duplicate a target. That promotes referential integrity from a
*head-only* check to a *commit-time* server-enforced invariant, and makes the guard non-vacuous in the strongest way —
a rejection is a distinct, seed-reproducible oracle failure pinpointing the exact commit whose package was invalid,
which a well-behaved client (well-formed delete scrub + finding-#3 well-formed merge re-record) must never produce. A
negative probe confirms the validator has teeth: a deliberately dangling package (add an edge, then delete its target
without scrubbing) is rejected, while the well-formed scrub-then-delete package is accepted.

…and **replay + shrink**, the design note's step-5 mechanism (["keep shrinking in engine-soak"](#recommended-shape--build-order)).
A run is captured as its `spec` + generated `steps`; a captured plan replays **deterministically** (replay consumes no
PRNG, the oracle is pure), so `runScenario(spec, steps)` is a stable pass/fail predicate. A classic delta-debugger
(`ddmin`) removes steps while the run still fails, converging on a **minimal reproducer** — itself a runnable regression
fixture. This is exactly how a non-deterministic browser-storage / multi-process soak failure is meant to be diagnosed: capture its seed + plan
JSON, replay it here, and shrink in the deterministic tier. A `--selftest-shrink` mode validates the machinery without
waiting for a real regression — it injects a planted finding-#1 fault (a reference edit pointing at a non-existent
element, which the rejecting server refuses), sweeps for the first failing seed, shrinks it, and asserts the minimal
plan still fails, is far smaller, and is deterministic across two shrinks; a ~70-step plan reduces to a **single**
orphan-reference edit.

A dedicated **mid-commit crash** scenario (deterministic, no seed) covers the crash window the edit-time axis does not:
the server **accepts** a commit but the ack is lost before the client records it, then the client crashes and recovers.
Recovery must be **idempotent** — on reopen the durable pending sits at the old base while the head has already advanced
by that very commit, so reconciling must recognize the pending is already in head and converge without re-committing it.
Building this **surfaced a real engine gap and fixed it:** the merge's Phase-2 rerecord left a single-valued *no-op*
(`old == new`, e.g. reconciling one's own already-committed identical edit) in the merged pending, which then
re-committed as a redundant empty version. The fix extends `MergeRerecord`'s existing no-op elision — already applied to
double-removes and unique/set-union adds — to attribute / single-reference / map operations, so a rerecorded no-op is
dropped. It lands in the **shared merge core**, so the desktop and CLI clients gain the same idempotent recovery; one
parity golden's `mergedPending` shrank from a no-op to `[]`, regenerated across both fixture generators, and the whole
parity gate stays 19/19 (18/18 conflicts).

19 default scenarios + a soak (clean + adversarial+crash at 5×8×5) all green and deterministic.

**the browser-storage tier is now built too** (build-order step 3), as `vellum-client-web/e2e/run-browser-storage.mjs` over the shared live-browser
`harness.mjs`: the engine-soak spine (diverge → contend → converge) run over the **real** browser substrate — OPFS pending logs,
IndexedDB snapshots, Web Workers, the Web Locks single-writer — against a live Vellum server, scaling the single-actor
`run-live-loop.mjs` to several actors across workers, pages, and contexts. Two checks, each exercising what the in-memory
engine-soak tier structurally cannot: (A) **multi-user convergence** — two users in two isolated browser *contexts* (each its own
OPFS + IndexedDB) diverge offline then contend commits against the live server, the second rebasing onto the first, both
converging to one head carrying both edits and value-equal there; (B) **cross-tab shared-store recovery** — two tabs
of one context (shared OPFS + IndexedDB + Web Locks) over one workspace, where tab 2's checkout recovers the durable
state tab 1 left in the shared stores (no clobber) and both name the same `vellum:writer:{projectId}` lock; and (C) the
**simultaneous multi-tab race** — two *live* workers on one workspace at once, where the second is refused with a typed
`WorkspaceBusyError` (not an opaque OPFS `NoModificationAllowedError`), the holder keeps working, and the second is
admitted once the holder releases. 16/16 checks, stable across repeated runs; skips (not fails) without the server dist /
bundle / JDK / Chromium.

The `single-writer` check resolved the open question the earlier draft flagged. OPFS synchronous access handles are **exclusive per file
per origin**, and the pending log acquires its handle at worker start (outside the per-mutation Web Lock), so two live
workers on one workspace genuinely cannot coexist — the browser enforces single-writer at the storage layer. The fix
was to make that a *first-class* contract rather than an opaque DOMException: `pending/opfs.ts` classifies the
contention (`isExclusiveAccessError`) and raises the typed `WorkspaceBusyError` (a status-0 local `VellumError`), whose
kind is preserved across the worker→main handshake so a second tab can catch it and open read-only or wait. A unit test
pins the classification and the boundary mapping; `single-writer` pins the end-to-end behavior in a real browser.

A **gated N-user soak** (`run-browser-storage.mjs --soak`, the analog of `-Dvellum.torture=true`) scales the `convergence` check's oracle:
`WB_SOAK_USERS` (default 4) users in isolated contexts, each owning one attribute of a shared element, run
`WB_SOAK_ROUNDS` (default 3) rounds of edit-offline-then-contend against the live server, and the converged head must
carry every user's latest value with all N real-browser replicas value-equal — green and stable (19/19 with the soak).

**the multi-process tier is built too** (build-order step 4, the final tier), as `vellum-client-web/e2e/run-multi-process.mjs` over the same
`harness.mjs` (which now hands the driver a `launchBrowser` factory): each user runs in a **separate Chromium process**
— its own OPFS/IndexedDB and event loop, sharing nothing with the others but the live server — so it is the closest the
harness gets to real independent clients (OS-level concurrency + process isolation, where the browser-storage tier's users are isolated
contexts inside one process). the browser-storage tier's `convergence` oracle, run across processes: N users diverge offline on distinct
attributes, contend against the live server, drain, and the converged head must carry every edit with all N cross-process
replicas value-equal. 2 processes on the fast path; `--soak` scales to `WC_USERS` (default 3). The tier ladder — **engine-soak
(deterministic, shrinkable) → browser-storage (real browser, multi-context) → multi-process (multi-process)** — is now complete.

Still deferred: *racing* the two live tabs' commits with a mid-commit reload (rather than the clean hold/refuse/release
handshake the browser-storage tier's `single-writer` check asserts) — inherently non-deterministic, with no reliable way to terminate the worker precisely
mid-commit; its failures shrink back deterministically in the engine-soak tier via the replay + shrink path above.

**Exactly-once commit recovery — now wired end-to-end.** The mid-commit scenario originally surfaced a gap: full
exactly-once recovery for *non-idempotent* ops (a non-unique multi-valued add re-committed after an ack-loss) needs the
client idempotency token (`CommitToken`, spec §14.3). The server-side dedup (`RepositoryService` +
`InMemoryCommitTokenStore`) and the HTTP `X-Idempotency-Key` header were already in place; the **browser `WorkspaceHost`**
was the only unwired client (it sent `commitToken: null`). It now mints a durable token per commit batch — write-ahead in
the pending-log header, reused across retries and restarts, cleared on a confirmed commit, normalized away when a lingering
token survives over empty pending — mirroring the desktop `ProjectSpace` / `SynchronizationController`. The live E2E
(`run-live-loop.mjs`) proves it against the real server: a retry with the same key de-duplicates to the same version
without advancing the head. So exactly-once now holds for *all* op types, not just the no-op-elidable ones.

The recovery ordering the token relies on is now a first-class facade verb. The mid-commit scenario showed recovery must
**commit first, then reconcile** — `update`-then-`commit` re-applies the pending onto our own just-committed version
locally before the token can de-dupe, double-applying a non-idempotent op. That commit-first loop is
`WorkspaceHost.commitWithRebase` / `WorkspaceFacade.commitWithRebase` (spec §7.1): commit, and on a stale base
(`ConflictError`) reconcile under the policy and retry. It is unit-tested (direct and through the worker RPC + write
lock) and driven end-to-end in `run-live-loop.mjs` from a genuinely stale base through a real HTTP 409 → reconcile →
retry, landing COMMITTED on the live head — the live counterpart to the deterministic engine-soak token proof.
