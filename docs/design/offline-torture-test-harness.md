# An offline multi-user torture / stress test harness

**Status:** design note + **built well past the first tier.** Tier A is green, and so are **Tier B** (the EMF
driver), **Tier C** (the HTTP substrate over a loopback Jetty server) and **Tier D** (the JDBC fleet) — each
recorded in its own realization section below, alongside the shrinker, the adversarial axes and the extra oracle
layers. §Prototype status describes the Tier-A spine only, and is the *first* tier rather than the last. This records the options and the seams a
harness stands on. Its whole substrate already exists as headless, injectable pieces (the offline-first client
runtime, the operation algebra, the conflict/merge engine, the in-process server), and several existing tests are
two-thirds of the way there ([`ConcurrencyInvariantTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/server/ConcurrencyInvariantTest.java),
[`TwoClientSyncTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/example/TwoClientSyncTest.java),
the [harvest](emfstore-test-harvest.md) corpus). The **recommended-shape spine is built** — see
[§Prototype status](#prototype-status).

**Related:** [emfstore-test-harvest.md](emfstore-test-harvest.md) (the difficulty corpus a harness seeds from),
[vellum-offline-client.md](vellum-offline-client.md) / [ADR 0006](../adr/0006-offline-first-client-architecture.md)
(the offline-first runtime being tortured), [reservation-conflict-detection.md](reservation-conflict-detection.md)
and [customizing-conflict-detection.md](customizing-conflict-detection.md) (the conflict engine and its policy seams),
[join-merge-policy-seam.md](join-merge-policy-seam.md) (convergent merge). The master spec §8 (conflict) / §9 (merge)
state the axioms the oracle checks.

---

## What "torture" has to mean

A harness earns its keep by letting each of **eight axes** be dialed independently:

1. **Operation-type variety** — every op in the `repository-core` catalog: `AttributeOperation`,
   `MultiAttributeOperation` + `MAttributeMoveOperation`, `SingleReferenceOperation`, `MultiReferenceOperation` +
   `MReferenceMoveOperation`, `MapOperation`, `FeatureMapOperation` + `FeatureMapMoveOperation`,
   `CreateDeleteOperation`, and `CompositeOperation` nesting.
2. **Concurrency / interleaving** — many clients touching the same element / feature / index.
3. **Offline ↔ online transitions** — diverge while partitioned, then reconnect-and-drain.
4. **Divergence depth** — 1 vs 1000 pending ops before a sync.
5. **Merge policy** — `PreferLocalPolicy` / `JoinMergePolicy` / `TimeBasedLwwPolicy` / `InteractiveMergePolicy` /
   `AbortOnHardConflictPolicy`.
6. **Access patterns** — share, checkout, commit, update, `sync` (locked), history/tags, ACL, blobs/files,
   presence, auto-update admission, quotas / rate limits, branches.
7. **Crash / recovery** — durable pending-log replay mid-flight.
8. **Scale / soak** — thread count, rounds, model size, run duration.

The two hard problems are the two hard problems of any fuzzer: **a reproducible workload** and **a correctness
oracle**. Everything below serves those.

## The one enabling fact

Vellum's transport-agnostic seam is `RepositoryEndpoint`
([`repository-core/.../api/RepositoryEndpoint.java`](../../repository-core/src/main/java/com/humanfactor/emf/repository/api/RepositoryEndpoint.java)),
and `RepositoryService(new InMemoryPersistenceProvider())` implements it. **Many client
`SynchronizationController`s can point at one in-process server with zero networking** — exactly what
`TwoClientSyncTest` and `OfflineReconnectSyncTest` do. A deterministic correctness harness needs no HTTP at all;
the wire is one optional substrate, not the foundation.

---

## Option 1 — the substrate

The biggest choice. Make it a pluggable backend and run the *same scenario* against each tier:

| Tier | Substrate | Exercises | Cost / determinism |
|---|---|---|---|
| **A — in-process direct SDK** | one `RepositoryService` + N × (`ProjectSpace` + `SynchronizationController` + recorder) | op algebra, conflict detection, merge, offline / divergence, crash-recover | fastest, fully deterministic — **the default engine** |
| **B — EMF-driven** | Tier A, but edits go through an EMF recorder on an `XMIResource` | the notification → operation translator itself | slightly slower; the "EMF-command-driven" requirement lives here |
| **C — HTTP / Jetty loopback** | `RepositoryHttpServer` / `JettyHttpServer` on port 0 + `RepositoryHttpClient` per client | wire codecs, SSE auto-update, sessions / re-auth, rate limits | real I/O; async-flaky |
| **D — JDBC fleet** | `Cluster.of(Backend.JDBC)` — 4 `RepositoryService`s over one H2 datasource with `JdbcCommitCoordinator` / `JdbcLockStore` | cross-node commit coordination, lock contention, exactly-once | slowest; the real distributed tier |

`ConcurrencyInvariantTest` already parameterizes `IN_MEMORY` vs `JDBC` with `@EnumSource(Backend.class)` and its
inner `Cluster implements AutoCloseable` — **extend that, don't reinvent it.**

> **Caveat.** The pre-built clientkit sync wiring — `ControllerSyncGateway`, `OutboxPusher.ProjectSource` — is typed
> to the *concrete* `RepositoryHttpClient`, not the `RepositoryEndpoint` interface. So Tier A should drive
> `SynchronizationController` directly (as the in-process tests do) and reserve `ControllerSyncGateway` for Tier C.

## Option 2 — how the harness drives edits ("EMF-command-driven")

Two drivers produce the **identical operation stream**, and that equality is itself a free oracle:

- **Neutral driver — `ApiChangeRecorder`** on a `ProjectSpace`. Its seven mutators
  (`create` / `delete` / `setAttribute` / `setSingleReference` / `addToReference` / `removeFromReference` /
  `moveReference`) map 1:1 onto the operation catalog, no EMF runtime, and the caller supplies `ModelElementId`s so
  identity is controllable. Fastest, most deterministic.
- **EMF driver.** `NotificationChangeRecorder` (ordinary `eSet` / `EList` edits translated by
  `NotificationTranslator`), or — to honor *command*-driven literally —
  **`CommandStackChangeRecorder`**, where one EMF `Command` = one `CompositeOperation`. `TransactionalChangeRecorder`
  records the *net* change of a transaction (coalescing + `Canonization`).

**Design move — edit intents.** Define the workload as abstract **edit intents** (seed → a stream of "set feature F
on E to V", "move child i→j", "add contained child", …). Have *both* drivers realize the same intent stream, and
assert the two pending op-streams are equal after `Canonization.canonize`. That turns "torture the sync engine" into
*also* "differentially test the EMF notification translator" — high value, since feature-map / multi-attribute MOVE
bugs have historically hidden there (see the [feature-map MOVE drop](emfstore-test-harvest.md) history).

**Coverage.** Weight the generator across the full catalog and seed the *shapes* from the existing difficulty
corpus: the topology metamodel
[`topology.ecore`](../../repository-integration-tests/src/test/resources/models/topology.ecore) (1:1 / 1:N / N:M
opposites + containment) and
[`HarvestSupport`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/harvest/HarvestSupport.java)
(the EMFStore-harvested edge cases with known HARD/SOFT/NONE severities).
[`GutenbergFixture.applyEdits(recorder, count, seed)`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/client/GutenbergFixture.java)
is a ready-made seeded edit-mix to extend. Respect the "storable value" constraint (scalars / enum-names /
factory-strings) for attribute / map / feature-map values.

## Option 3 — the concurrency & interleaving model

Want **both**, in this priority:

- **3a. Logical scheduler (primary).** Single JVM thread; a seeded scheduler interleaves *client steps* (edit /
  commit / update / go-offline / reconnect / crash). Deterministic, replayable, **shrinkable** — this is where you
  find *and reproduce* correctness bugs. Drive every time-like input by hand (Option 5) so there is nothing to be
  flaky about.
- **3b. Real multi-thread contention (opt-in).** The `ConcurrencyInvariantTest` pattern — a fixed pool + a
  `CyclicBarrier` lining all clients on one base so they fire together. This exercises genuine
  commit-coordinator / lock races the logical scheduler cannot. Less deterministic; gate it, and on failure capture
  the seed + thread trace.

**Replay + shrinking** is the single highest-leverage feature: on failure, persist the seed and the realized
edit/schedule log; a shrinker that drops steps and re-checks the invariant turns a 10,000-op failure into a minimal
repro.

## Option 4 — the oracle (what makes it a *test*, not a load generator)

Vellum hands you an unusually rich oracle set; layer them:

- **Convergence (headline).** After all clients drain to a common head with empty pending, every client's `Project`
  must `equals` a fresh `checkout(head)`. `InMemoryProject` has value-equality + deep `copy()`. Grounded in
  `TwoClientSyncTest`.
- **Reference model.** The server linearizes commits (one wins per round, contiguous single-parent chain), so the
  expected converged state = replaying the accepted `ChangePackage`s in version order onto the base. Compare the
  distributed run to that serial replay.
- **Server invariants** (from `ConcurrencyInvariantTest`): INV-1 no lost update (`assertContiguous` version chain),
  INV-2 exactly-once under a repeated `CommitToken`, INV-3 single lock holder, INV-4 durable-workspace isolation.
- **Algebra axioms** (from
  [`AlgebraAxiomsTest`](../../repository-core/src/test/java/com/humanfactor/emf/repository/operation/AlgebraAxiomsTest.java)):
  `reverse().reverse() == op`; `(m + o) + o⁻¹ == m`; and **abort leaves the workspace byte-identical**
  (`MergerTest`).
- **Detector self-agreement** (from
  [`ReservationConflictDetectorTest`](../../repository-core/src/test/java/com/humanfactor/emf/repository/conflict/ReservationConflictDetectorTest.java)):
  `conflicts(a,b) == conflicts(b,a)` (symmetry), and pairwise ≡ reservation-indexed ≡ brute-force — free to assert
  on every generated op pair.
- **Canonicalization idempotence:** `canonize(canonize(x)) == canonize(x)`; and canonize-both-sides must not change
  the merge outcome versus raw.
- **Policy-specific:** keyed-uniqueness never yields two same-key elements post-merge; join features reach the
  semilattice LUB regardless of arrival order (`JoinMergePolicyTest` samples the laws).
- **Differential agreements:** neutral-driver vs EMF-driver op streams (Option 2); Tier-A vs Tier-C (fake-vs-HTTP)
  via the testkit `*Contract` classes; wire-codec round-trips (`WireCodecTest`).

> **Consideration.** `unordered` features and mis-declared joins *lower* severity **by the author's assertion** — a
> "conflict that wasn't caught" under an unordered feature may be correct policy, not a bug. The oracle must know the
> configured `FeatureConflictPolicy` / `FeatureJoins` to grade correctly, so policy is part of the scenario spec,
> never hard-coded.

## Option 5 — determinism & reproducibility (make-or-break)

Everything the runtime reads as "time" or "environment" is an injectable seam. Drive them by hand; never start the
daemons:

- **Connectivity** —
  [`ConnectivityMonitor(Reachability probe, initial)`](../../repository-clientkit/src/main/java/com/humanfactor/emf/repository/clientkit/net/ConnectivityMonitor.java)
  with a fake probe; flip via `reportUnreachable()` / `reportReachable()` / `checkNow()`. Do **not** call
  `startHeartbeat`.
- **Sync draining** — `SyncEngine(monitor, pusher, Runnable::run)`: a synchronous executor makes drains
  deterministic (the `SyncEngineTest` pattern).
- **Auto-update** — feed `AutoUpdater` a fake `RemoteCommitNotifier` and hand it `VersionEvent`s directly; control
  "mid-edit" via a hand-driven `EditActivity` feeding `DeferWhileDirtyGuard` / `IdleOnlyGuard` (the idle threshold is
  constructor-injected).
- **Time / LWW** — `LogMessage` takes an explicit `Instant`; the Tier-B `Merger` overload takes commit timestamps.
  Supply them from the scenario, not the wall clock.
- **Identity** — supply `ModelElementId`s (or `deriveFrom(parent, discriminator)`) instead of `ModelElementId.create()`'s
  random UUID, or the converged-state comparison becomes non-deterministic.
- **Iteration order** — stay on the `LinkedHashMap`-backed core structures; watch for stray `HashSet` / `HashMap` in
  harness code.

Follow the established gating conventions: `-Dvellum.stress=true` (crank threads/rounds) and `@EnabledIfSystemProperty`
for long runs; add a `-Dvellum.torture.seed` so a CI failure prints a one-line reproducer. **The intermittent
`PresenceOverJettyTest` timeout is the cautionary tale** — anything waiting on a real async deadline eventually goes
red under load, so keep the correctness engine off wall-clocks entirely and confine timing to the opt-in Tier-C / 3b
variants.

## Option 6 — the configurability surface

A `ScenarioSpec` (fluent builder now; YAML/JSON later for data-driven suites) with knobs: client count, rounds /
duration, **op-type weights**, metamodel + dataset (`topology.ecore` / `GutenbergModel.generate(...)` size),
**conflict rate** (`AlwaysConflictDetection` vs `FineGrainedConflictDetection`), **merge policy**, **feature policy**
(`FeatureConflictPolicy` ordered/unordered/keyed + `FeatureJoins`), P(offline), P(crash-restart), **substrate**
(Tier A/B/C/D), admission guard, and the scale / gating knobs. A seed fixes the whole run.

---

## Recommended shape

A small harness *library* in `repository-integration-tests` under a new `it/torture/` package, reusing
`HarvestSupport`, `GutenbergFixture`, and the `Cluster` / `ConcurrencyInvariantTest` patterns rather than greenfield:

1. **`ScenarioSpec`** — seeded, fully configurable → a deterministic stream of edit intents + a schedule.
2. **`ClientActor`** — `ProjectSpace` (durability on via `enableDurability` / `recover`) + a recorder (neutral *or*
   EMF) + `SynchronizationController` + hand-driven `ConnectivityMonitor` / `SyncEngine` / `AutoUpdater`.
3. **`Backend`** — pluggable in-process / HTTP-loopback / JDBC-fleet.
4. **`LogicalScheduler`** (default) interleaving actor steps from the seed; opt-in `BarrierRunner` for real
   contention.
5. **`Oracle`** — convergence + serial-replay reference + the INV-* / algebra / detector-agreement / codec checks,
   policy-aware.
6. **Replay + shrink** on failure; emit the seed, the op log, and a `DiagnosticsRecorder` trace.

**Build order.** Start at Tier A + logical scheduler + convergence / serial-replay oracle (highest bug-yield per
line), then layer in offline / crash, then Tier C/D and real-thread contention as gated stress tiers. Keep it
**distinct from the existing `-Dvellum.bench` throughput tier** — this harness answers "did we stay *correct* under
chaos," not "how fast."

## Concrete per-client wiring (Tier A)

```
Project project            = new InMemoryProject();                 // or an EmfProject via EmfModelMapper
ProjectSpace space         = new ProjectSpace(id, project, checkoutVersion);
space.enableDurability(tmpDir);                                     // crash/restart torture
ApiChangeRecorder recorder = new ApiChangeRecorder(...); recorder.install(space);
SynchronizationController c = new SynchronizationController(
        sharedRepositoryService, space, Branch.DEFAULT,
        new FineGrainedConflictDetection(), clientId);             // one shared server for all clients

ConnectivityMonitor net    = new ConnectivityMonitor(fakeProbe, ONLINE);
SyncEngine engine          = new SyncEngine(net, pusher, Runnable::run);   // synchronous, deterministic
AutoUpdater auto           = new AutoUpdater(id, branch, gateway, fakeNotifier)
                                 .withAdmission(new DeferWhileDirtyGuard(), editActivity);
```

Share one `RepositoryService(new InMemoryPersistenceProvider()).withNotifications(bus)` across every client. Flip
`net.reportUnreachable()` / `reportReachable()` to partition; feed `fakeNotifier` a `VersionEvent` to trigger
auto-update; simulate a crash by discarding the actor and calling
`ProjectSpace.recover(dir, service.checkoutVersion(id, cachedBase).project())`. Nothing is asynchronous unless you
choose Tier C / mode 3b.

## Prototype status

The Tier-A spine is built and green under
[`repository-integration-tests/.../it/torture/`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/)
— the six pieces of the recommended shape, in ~350 lines:

- **`ScenarioSpec`** — the seeded, configurable run description (clients / rounds / edits / model size / sync
  probability / seed), with wither knobs.
- **`LogicalScheduler`** — `plan(spec)` returns the whole interleaving as a flat `List<Step>`, a pure function of the
  seed (so it is replay-ready).
- **`TortureShrinker`** — delta-debugging on a failing `ScenarioSpec`: greedily reduce clients, then rounds, then
  edits-per-round to the smallest values at which a predicate still reproduces (the seed held fixed, so every
  candidate stays a reproducible run), iterating to a fixpoint. `reproducesFailure` is the standard predicate (run it,
  any throwable is a reproduction), so a failing 8×60 soak collapses to the minimal spec a human then debugs.
- **`ClientActor`** — the Tier-A trio (`ProjectSpace` + `ApiChangeRecorder` + `SynchronizationController`) with the
  optimistic-commit-**with-rebase** loop (`PreferLocalPolicy` on `REJECTED`) that drives divergent actors back to one
  history.
- **`EditGenerator`** — a seeded workload across the **full operation catalog**: attribute, single/multi reference
  (+ move), create/delete, and composite via the neutral recorder; multi-attribute (+ move), map, and feature-map
  (+ move) constructed directly and applied-then-recorded. Small feature pools force cross-actor collisions; a per-kind
  histogram lets the test assert every one of the 15 op variants fired.
- **`TortureHarness`** — shares a seeded `GutenbergFixture.small(...)` model on one in-process
  `RepositoryService(InMemoryPersistenceProvider)`, checks out N actors, runs the plan, drains everyone to a common
  head, and invokes the oracle. Single-threaded, wall-clock-free, seed-deterministic.
- **`ConvergenceOracle`** — the layered oracle, run on every tier and both schedulers. (1) Every drained actor's
  `Project` equals a fresh `checkout(head)` (the headline convergence invariant; `InMemoryProject` has value equality).
  (2) **Referential integrity** — no reference at the converged head names an absent element (the adversarial delete
  scenarios' guard). (3) **Reference uniqueness** — no multi-valued reference names the same target twice (set-union).
  (4) **Serial-replay reference** — replaying the accepted commit history (`getChanges(base → head)`) onto the base
  snapshot reproduces head, so the replicas agree on the *right* state, not merely on *a* state. (5)
  **Reverse-cancellation** — reversing the whole history op-by-op lands back on base, so the accepted history (merge
  commits included, since the merger now re-records them well-formed — finding #3) is cleanly invertible. (6) **INV-1**
  — the accepted version chain is contiguous, single-parent, strictly increasing (no lost/phantom versions). (7)
  **Algebra axiom** `(o⁻¹)⁻¹ = o` per committed operation. (8) **Detector self-agreement** — the conflict detector is
  symmetric and its reservation path agrees with the pairwise strategy, on the real ops the run produced (bounded to a
  seed-fixed prefix). Checks 6–8 are the design note's [extra oracles](#the-extra-oracle-layers-inv-1--algebra-axiom--detector-agreement).
- **`TierATortureTest`** — convergence across six seeds, a full-catalog-coverage case, a deep-divergence ("offline
  longer") case, an **adversarial cross-element** case (delete-vs-reference + double-delete), a **crash/restart** case
  (actors crash mid-edit and recover from their durable pending log), and three `-Dvellum.torture=true`-gated soaks
  (plain, adversarial, and crash+adversarial combined).

What this locks in is the spine — *seed → schedule → actors over a shared server → convergence oracle* — driving the
whole operation algebra, with the default cases running in ~1 s. The oracle now carries three checks (convergence,
referential integrity, serial-replay reference), and the chaos axes now include **crash/restart with durable recovery**
(`ScenarioSpec.crashProbability()`: an actor's `ProjectSpace` is discarded and rebuilt via `ProjectSpace.recover` from
its on-disk pending log, then must still converge). The **EMF driver** (Option 2 / Tier B) is now realized — see the
[EMF driver realization](#the-emf-driver-realization-tier-b) below. **Real-thread contention (3b)** is now realized too
— see the [real-thread contention realization](#the-real-thread-contention-realization-3b) below. The **HTTP substrate
(Tier C)** is now realized as well — the same actors and plan run over a real loopback Jetty server, see the
[HTTP substrate realization](#the-http-substrate-realization-tier-c) below — as is the **JDBC fleet (Tier D)**, the same
actors and plan spread across a multi-node fleet over one shared datastore, see the
[JDBC fleet realization](#the-jdbc-fleet-realization-tier-d) below. **All four substrate tiers (A–D) are now realized.**
The **extra oracle layers** the design note enumerated — INV-1, the per-operation algebra axiom, and detector
self-agreement — are now realized as well, folded into the `ConvergenceOracle` so every tier asserts them; see
[the extra oracle layers](#the-extra-oracle-layers-inv-1--algebra-axiom--detector-agreement) below. What is deliberately
still stubbed is the literal offline seam (`ConnectivityMonitor`/`SyncEngine`), modelled only as deferred sync.

### Findings surfaced while building the generator

Widening past attribute edits immediately turned up two things — the harness working as intended:

1. **Cross-element integrity: delete-vs-reference and concurrent double-delete (now HANDLED).** The server validates
   change packages (rejects *use-before-create* and *delete-of-unknown*), so a well-behaved client must reconcile
   dangling references and double-deletes *before* committing, not just rebase on reject. Three pieces close this,
   working together:

   - **A delete is a well-behaved `EcoreUtil.delete`.** `ApiChangeRecorder.delete` now scrubs every inbound reference
     to the element (across the whole model) as one reversible `CompositeOperation`, then removes it — the same
     operation sequence the EMF `NotificationChangeRecorder` produces. So a client never *locally* strands a reference
     it can see, and the change package it commits is dangling-free.

   - **The merge reconciles the concurrent cases** (`Merger` Phase 2b — a delete is authoritative across elements).
     After rerecording, any reference left naming a merge-deleted element is scrubbed (delete-vs-reference, when the
     inbound edge was added by *another* actor and so wasn't visible at delete time), and a kept local delete the
     incoming span already applied is dropped — descending into composites, since a well-behaved delete nests its
     delete under the scrubs (concurrent double-delete, else the server rejects "delete of unknown element"). Both
     preserve the load-bearing invariant *committing `mergedPending` onto head reproduces the local workspace*. Pinned
     by [`MergeIntegrityReconciliationTest`](../../repository-core/src/test/java/com/humanfactor/emf/repository/merge/MergeIntegrityReconciliationTest.java).

   - **The harness exercises it end to end.** `ScenarioSpec.adversarial()` seeds a small shared pool of deletable
     `victim-*` elements that actors both **reference** and **delete**; concurrent offline runs then produce
     delete-vs-reference and double-delete collisions on every sync. The `ConvergenceOracle` gained a **referential
     integrity** check (no reference names an absent element at the converged head), and
     [`TierATortureTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/TierATortureTest.java)
     runs the adversarial scenario across seeds plus a gated 50-seed × 8-client × 60-round soak — all converge,
     referentially consistent, with no rejected commits.
2. **Concurrent edits to a multi-valued feature with repeated values did not converge (now FIXED).** Two actors adding
   the same target to a multi-*reference* (or the same value to a multi-*attribute*), and concurrent add/remove/move
   interleavings once a value repeats in a list, left replica-dependent duplicates or orderings. This turned out to be a
   family of value-vs-index fidelity defects in the operation algebra and sync paths — found in stages (**2a**, **2b**
   below), each a case of code assuming a value's first occurrence where a recorded index was what mattered. All are
   fixed; the generator no longer needs its unique-valued restriction, and convergence with repeated values is now a
   standing regression test. (Finding **#4** later refined *where* repeated values are legal: multi-valued **attributes**
   keep this bag behavior, while **references** were made unique — so the reference form of this convergence is now
   set-union. The #2a/#2b machinery below is what both feature kinds still run on and is unchanged.)

   **2a — the remove-inverse defect (FIXED).** `MultiReferenceOperation.apply` and `MultiAttributeOperation.apply`
   implemented the *remove* branch as `list.removeAll(values)` — deleting **every** occurrence and ignoring the recorded
   `index` — whereas *add* is `list.addAll(index, values)`, inserting **one** occurrence at a position. So `remove` was
   not the faithful inverse of `add` once a value repeats: `reverse(add X)` over `[X, X]` yielded `[]`, not `[X]`,
   breaking the algebra axiom `(m + o) + o⁻¹ == m` that `Merger`'s rerecord phase relies on. Reachable via non-unique
   (bag) EMF attributes and via JSON-LD / Rubric / neutral references — a latent correctness bug, not a set-vs-bag
   precondition. **Fix:** the remove branch is now index-precise *when it can be* — if the contiguous block at `index`
   equals `values` (the reverse-of-add and index-recorded single/range remove) it is cleared positionally, the exact
   inverse of `addAll(index, values)` even with duplicate values; otherwise (a non-contiguous multi-remove, or drifted
   index) it falls back to value-based removal, preserving the prior `removeAll` behavior and every existing
   canonization/codec test. Applied in both operation classes via a shared `removeBlockOrValues` helper. Verified by
   [`MultiValuedRemoveInverseTest`](../../repository-core/src/test/java/com/humanfactor/emf/repository/operation/MultiValuedRemoveInverseTest.java)
   (reverse faithfulness, order-preserving) and the end-to-end
   [`SameValueAddConvergenceTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/SameValueAddConvergenceTest.java)
   (two clients add the same value → converge to `[x, x]`); full `repository-core` suite green.

   **2b — ordered-sequence duplicate convergence (FIXED).** With 2a fixed, the counts converge, but a harder soak (the
   generator relaxed to allow duplicates from a tiny `{x, y}` pool, so values repeat in one list) still found an
   **ordering** divergence: same multiset, different order — e.g. head `[x, x, x, y]` but a replica `[y, x, x, x]`.

   **Diagnosis — corrected.** An earlier reading of this defect blamed *absolute indices that rebase does not transform*
   and concluded it needed operational transformation (OT) or a CRDT sequence — a large architectural change. That was
   **wrong**. The gated probe
   ([`OrderedListConvergenceTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/OrderedListConvergenceTest.java)),
   driven to a per-step verbose trace, showed the divergences were **deterministic** (they reproduce every run; the
   suspected identity-hash "Heisenbug" was a red herring — `PreferLocalPolicy` rejects nothing, so `IdentityHashMap`
   iteration order never affects the outcome) and were a **chain of three more bounded value-vs-index fidelity defects**,
   all the same shape as 2a — code that assumes a value's *first* occurrence when a recorded *index* is what matters, or
   that treats an index-recorded op as index-ignoring once a value repeats:

   1. **Move ops removed the wrong occurrence.** `MReferenceMoveOperation.apply` (and `MAttributeMoveOperation`,
      `FeatureMapMoveOperation`) did `list.remove(value)` — deleting the **first** occurrence, ignoring the recorded
      `oldIndex` — so moving a duplicate mutated the wrong element and `reverse()` was not faithful. Fixed with a shared
      `MultiReferenceOperation.removeAtIndexOrValue` (positional at `oldIndex` when it still holds the value; value
      fallback otherwise), mirroring 2a's `removeBlockOrValues`.
   2. **Canonization's add/remove relaxation was unsound for duplicates.** `Canonization.cancels` collapsed an
      `add v` immediately followed by a `remove v` *regardless of the remove's index*. Post-2a, `apply` removes
      **positionally**, so the true inverse of `add v@i` is exactly `remove v@i` (already caught by
      `b.equals(a.reverse())`); the index-ignoring relaxation therefore fired *only* when the recorder's
      `indexOf(value)` returned an **earlier duplicate** — precisely the case where collapsing drops a real reorder and
      diverges replicas. Removed; cancellation is now index-exact.
   3. **The incoming span was canonized before being applied.** `SynchronizationController.update()` and the `Merger`
      Phase-2 rerecord applied a *canonized* rewrite of the server's `base→head` span. Canonization assumes a
      well-formed history (each op recorded against its predecessor state); a rebased commit can carry an index-bearing
      op that lands via the value fallback, and canonizing across that is **not semantics-preserving** — it can
      annihilate a `remove@i`/`add@i` pair that was not a no-op. Fixed by applying the **raw** span verbatim (it is the
      exact sequence the server applied, so it reproduces head by construction), while still canonizing a separate
      **detection** view (`Merger.merge` now takes `incoming` for detection and `incomingApply` for the rerecord;
      conservative-detection §8.2 is preserved).

   With all three fixed the probe finds **no divergence** across its whole search (2–3 clients × 1–3 rounds × 5 000
   seeds each); it is now an **ungated convergence regression test**. No OT and no CRDT sequence were needed — ordered
   multi-valued features with repeated values converge under the existing operation-based rebase once the value/index
   fidelity holds end to end. The generator can now safely model repeated values. Verified by
   [`OrderedListConvergenceTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/OrderedListConvergenceTest.java),
   the updated `CanonizationTest` (index-exact cancellation; a duplicate add/remove is preserved as a reorder), and the
   full non-RCP reactor.

3. **Merge commits were forward-convergent but not cleanly invertible (now FIXED).** A reverse-cancellation oracle —
   reverse the whole accepted history op-by-op and land back on base — surfaced this. It held for a **merge-free**
   history (a single client's canonized commit stream reverses exactly) but **failed once any commit was rebased**.
   Root cause, the same family as #2b: the merger's Phase-2 rerecord re-applied the kept local operations onto a
   *different* incoming base without re-recording them, so a rebased commit carried an op with a stale
   {@code oldValue} (an attribute/single-ref/map set recorded against a value the incoming side changed) or a stale
   index (a multi-valued add/remove/move whose recorded position no longer lined up, applying via the value-fallback).
   That is <b>forward</b>-faithful — the serial-replay still reproduced head and every convergence check passed — but
   the op's {@code reverse()} restored the stale old value, or removed/re-inserted at the wrong position, so reversing
   the stored history did not exactly restore base. It never affected sync correctness (forward only, fixed in #2b via
   apply-raw); it bounded <b>exact single-version revert/undo across a merge commit</b>.

   **Fix.** [`MergeRerecord`](../../repository-core/src/main/java/com/humanfactor/emf/repository/merge/MergeRerecord.java)
   rebuilds each kept operation <b>well-formed against the state it actually lands on</b> during the rerecord: its
   recorded old value / index are set to what the workspace holds, and a remove of an already-absent value (a
   "double-remove" — both sides removed it) is dropped, the multi-valued analogue of the redundant-delete drop.
   Each rebuilt op has the identical forward effect, so convergence is untouched; because it is now recorded against
   its predecessor state, its reverse is faithful. An uncontended op rebuilds to itself, so clean merges record an
   identical package. The `ConvergenceOracle`'s reverse-cancellation check is now asserted on **every** run, and the
   full soaks — adversarial + crash + repeated values — reverse cleanly to base. Pinned by
   [`MergeRerecordTest`](../../repository-core/src/test/java/com/humanfactor/emf/repository/merge/MergeRerecordTest.java)
   and the always-on harness oracle; no OT and no CRDT were needed.

4. **The neutral model should not embrace duplicate *reference* values — references are unique (now FIXED).** Findings
   #2a/#2b made ordered multi-valued features with *repeated* values converge, and the reference tests then asserted
   set outcomes like `[x, x]`. Building the EMF driver (Tier B) surfaced the cost of that choice: EMF `EReference`s are
   **unique** (`isUnique()` is always true for a reference — the runtime `EList` rejects a second occurrence), so
   replaying a merge's neutral multi-reference add onto a live `EmfProject` tripped EMF's "no duplicates" constraint.
   The duplicate was never a *use case*: it was a **merge artifact** — two clients each adding the same target to a
   list that didn't have it, which the bag-semantics merge preserved as `[x, x]`. For a unique feature the correct
   merge of concurrent identical adds is one occurrence (idempotent add / set-union), which is *also* trivially
   convergent.

   **Decision.** Uniqueness is a **per-feature property** mirroring EMF's `isUnique()`, not a blanket neutral-model
   stance. Multi-valued **attributes** default to non-unique (a bag), so their bag semantics — and the whole #2a/#2b
   value-vs-index machinery, which they still require — are **kept unchanged**; an attribute opts into set semantics
   only when its schema declares it (`EAttribute.isUnique()`, or a Rubric attribute's `unique: true`), and the operation
   then carries `unique=true` and set-unions at merge exactly as a reference does (the attribute mirror of this fix,
   built out later under ADR 0013 — `MultiAttributeOperation.unique`, `MergeRerecord`, the EMF/Rubric seams).
   Multi-valued **references** are unique by default: the modeling idiom for "the same target N times" is an occurrence
   object, not a duplicate edge, and no metamodel that feeds the neutral model (EMF, and JSON-LD reference *sets*)
   wants duplicate references. Genuinely non-unique reference content (a JSON-LD mixed/ordered predicate) is the one
   exception and is represented explicitly.

   **Fix (no new algebra, no OT/CRDT).** `MultiReferenceOperation` carries a `unique` flag (default `true`; the
   operation's `apply`/`reverse` stay literal and index-faithful — the flag is metadata, so the primitive is unchanged
   and still shared with the non-unique attribute path). Uniqueness is enforced at the two edit-production choke
   points, exactly where EMF enforces it (at mutation) and where concurrency introduces it (at merge):
   - **Producers** skip a duplicate-producing reference add: [`ApiChangeRecorder.addToReference`](../../repository-client/src/main/java/com/humanfactor/emf/repository/client/ApiChangeRecorder.java)
     and [`JsonLdEditor.addReference`](../../repository-clientkit-jsonld/src/main/java/com/humanfactor/emf/repository/clientkit/jsonld/JsonLdEditor.java)
     no-op an add of an already-present target (mirroring EMF's `EList`). The EMF `NotificationChangeRecorder` needs no
     change — EMF never emits an add that its unique `EList` rejected. JSON-LD *mixed/ordered* content stays non-unique
     (stamped `unique=false`).
   - **The merge** re-records a synthesized redundant add away: [`MergeRerecord`](../../repository-core/src/main/java/com/humanfactor/emf/repository/merge/MergeRerecord.java)
     trims already-present values from a unique reference add and drops the op if none remain — the add-analogue of the
     double-remove drop, so concurrent identical adds converge to one occurrence and the merge history stays cleanly
     invertible.

   The `unique` flag rides the wire and the durable pending log ([`WireCodec`](../../repository-core/src/main/java/com/humanfactor/emf/repository/transport/WireCodec.java),
   omitted only from the server version codec, which never re-records committed ops so never reads it — keeping the
   on-disk format and its golden fixtures unchanged). The `ConvergenceOracle` gained a **reference-uniqueness** check
   asserted on every run; [`SameValueAddConvergenceTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/SameValueAddConvergenceTest.java)
   pins concurrent same-target adds converging to `[x]`, while the ordered-with-duplicates convergence of #2b now lives
   on a non-unique **attribute** in [`OrderedListConvergenceTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/OrderedListConvergenceTest.java).
   With references unique, [`EmfDrivenConvergenceTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/EmfDrivenConvergenceTest.java)
   now drives multi-valued references through the live write-through EMF path with no impedance (finding #4 above,
   under the EMF driver). Verified by the full non-RCP reactor.

5. **A power cut mid-sync put a duplicated operation into permanent history (now FIXED).** The client-side crash
   axis used to be a clean `ProjectSpace.close()` between scheduler steps, so every durable write sequence had
   already run to completion and recovery always started from a state the code meant to leave behind.
   `PowerLossLog` armed inside the pending log changes that — the machine stops *between two writes of one
   sequence* — and the first thing the new axis produced was a failing oracle:
   `ConvergenceOracle.assertHistoryReversesToBase`, with two of thirty seeds failing harder still on an actor that
   never converged.

   **What was established, in order.** The power cut was the cause (replaying the identical plan with the fault
   disarmed passed); it was not an adversarial edge (a non-adversarial soak failed too); it was small (the shrinker
   reduced one seed to **6 clients × 1 round × 6 edits** with a single `POWER_CUT` step); and the accepted history
   held the same `MultiRef` operation twice, in **one change package**, committed by the power-cut actor.

   **The window.** Instrumenting the minimal run said where the machine stops: after two durable writes — the
   commit's write-ahead token header, then the rebase's batch swap — leaving `pending=13, base=v0` against a server
   head of `v2`, with a batch that was not the 12-op one the actor held before the sync. So the log held the batch
   the merger re-recorded **against head** while the header still named the base the client was on **before** the
   merge, and `SynchronizationController.rebaseOnto` wrote those two with no atomicity between them. The client
   resumed believing a rebased batch belonged at the old base, was refused for a stale base, and merged again.

   **What happened after that was inferred, and the inference did not survive being checked.** This write-up
   originally said a second merge over an already-merged batch is not idempotent, and pointed at the duplicated
   `MultiRef` as the proof. Built as a direct case in `repository-core` — a batch carrying a reconciliation scrub,
   then re-adding the edge, then deleting the element, merged against the same span — the merge *is* idempotent
   (merging its own output returns that output unchanged), the duplicate is *legitimate* (an add sits between the
   two removes, so both are needed), and the package reverses to head exactly. The duplicate was a symptom read as
   a mechanism. What is established is the pairing and the fix; the step from "wrong base" to "broken history" is
   not, and saying so is cheaper than leaving a plausible story where a measured one belongs.

   **Two wrong fixes, both measured.** Reversing the two writes is *worse*: better than twenty seeds in thirty fail,
   including `delete of unknown element`, because it pairs head with a batch recorded against the old base and the
   client commits it without ever merging. And guarding the merge — skipping a synthesized scrub the package already
   carries — helps (7 in 30 down to 5) while repairing the wrong end: at reconciliation time the edge is genuinely
   dangling, so the freshly synthesized scrub is the correct one and the *kept* copy is the stale one. Dropping that
   is not a filter either, since `MergeRerecord.normalizeAndApply` already drops a remove of an absent value and did
   not drop this one — the value was absent when it applied, and a later kept operation re-added the edge before the
   delete removed the element again.

   **The fix: the pair changes in one instant.** Neither file ordering is safe, so the base version stopped living
   only in the header sidecar. `PendingLog.rebase` is a seam that replaces the batch *and* the base together;
   `FilePendingLog` implements it by writing the base as a **stamp inside the staged log file** and swapping it in
   with the same `ATOMIC_MOVE` that swaps the batch, and `readHeader` prefers a live stamp over the sidecar. The
   sidecar write that follows is deliberately outside the atomic step — a loss there leaves the stamp answering,
   which recovers correctly — and any later header write retires the stamp with one four-byte positioned write, so
   the sidecar is authoritative again the moment it is the newer of the two.

   **Result.** The adversarial soak went from 7 failures in 30 to **0**, and the non-adversarial one from 3 to
   **0** — then 60 further Tier-A seeds (30–89) and 25 fleet seeds with client power cuts and server node deaths
   at once, none of which the fix was developed against, all passed. That distinction matters: the fix was written
   against seeds 0–29, so those seeds passing proves only that it addresses what it was aimed at. `PowerCutTortureTest.powerCutSoak` now runs the size that used to be red rather than a smaller one that
   passed. The store's own contract is pinned by `RebasePairsBatchWithBaseTest`, which stages the crash by putting
   the pre-rebase sidecar bytes back rather than injecting a fault — deliberately, because `PowerLossLog` counts a
   forwarded `rebase` as one durable write, which is true *because* the store makes it one, so a fault model that
   assumes the fix cannot falsify it.

   **What is not closed.** The browser's OPFS-backed `BridgedPendingLog` inherits the honest-but-not-atomic
   default, so a browser client keeps this exposure until its store grows a swap primitive that can carry the
   stamp.

6. **A refused durable write left an edit in the model that was in no durable record** — found by asking what
   the fault axes had in common rather than by running any of them.

   **How it was reached.** Four axes existed: a client quitting between operations, a machine dying inside a write
   sequence, a fleet node dying inside a commit, an answer that never came back. Every one is a variant of
   *something stopped*, and in every one the process under test is gone at the instant of the fault, so nothing
   observes the state the fault left — the next thing that runs is recovery. That is a whole half of the fault
   space missing: a write that is **refused** while the application keeps running. A full disk, a revoked quota, a
   volume remounted read-only. It is the most ordinary durability fault a desktop client meets and the only one
   where the process survives to hold an opinion about what happened — so it is the only one that can produce a
   *disagreement* between what the user is looking at and what is on disk.

   **What was measured.** `ProjectSpace.record` added the operation to the pending list and then appended it to
   the log. With one append refused, a probe measured an in-memory batch of **4** operations against a durable log
   of **3**. The edit was in the model, `hasPendingOperations()` agreed it was there, and the only notice was an
   exception thrown up through the command stack *after* the model had already changed — so the edit stayed on
   screen contradicting it. Quit, and the work was gone: no crash, nothing corrupt, nothing to recover from.

   **Fix.** A refused write is unwound — the operation leaves the pending list and is reversed out of the model,
   so the exception is true by the time the caller sees it. That is the trade `NodeDeathDuringCommitTest` already
   records on the server side, for the same reason: a visibly-undone edit costs a retype, a silently-dropped one
   costs the work. A crash is deliberately *not* treated this way and cannot be — a process that stopped does not
   run the handler; one that runs it is a process that was told no and is still alive to be told.

   The oracle in `FullDiskDuringRecordTest` is not an operation count, which is an encoding detail, but a
   canonical dump of every element, attribute and reference: **the model the user is looking at is the model a
   restart rebuilds**. It fails in both directions, which matters, because "leave it in neither place" is
   otherwise satisfiable by dropping every edit silently.

   **What is not closed.** `flush()` is the same question one level up and is not answered here. Under
   `DurabilityMode.BATCH` an append can succeed into a buffer and the *flush* fail, and then many operations are
   in memory and none on disk — an unwind of one operation cannot express that. Naming it rather than widening the
   claim: this finding covers the refused append, not the refused flush.

   Merge idempotence was listed here and is withdrawn: the one constructed case reproducing the shape the
   investigation pointed at is idempotent and reverses cleanly, so there is no evidence for the property failing.
   It may still fail in some shape nobody has built — that is true of most properties — but an unevidenced
   residual in a findings ledger is indistinguishable from a real one, which is worse than an empty line.


### The EMF driver realization (Tier B)

The harness above drives edits through the **neutral** `ApiChangeRecorder` (Option 2's default driver). The design's
"EMF-command-driven" requirement (Option 2, Tier B in the substrate table) asks for the *other* realization of the same
edit intents: ordinary EMF mutations — `eSet`, `EcoreUtil.create`, containment `EList` edits — on a live `XMIResource`,
translated to operations by the production `NotificationChangeRecorder` (an `EContentAdapter` on the resource). That
recorder is the actual onboarding path a modeling tool uses, so proving it lands on the *same* operation algebra —
convergence, referential integrity, serial-replay, clean invertibility — through concurrent merges is what closes the
"is the EMF seam wired to the same correctness the neutral harness proves?" question.
[`EmfDrivenConvergenceTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/EmfDrivenConvergenceTest.java)
does exactly that, reusing the `ConvergenceOracle` statics unchanged:

- **Per-client wiring.** Each client materializes its checkout as an `XMIResource` (`EmfModelMapper.toResource`), wraps
  it as a write-through [`EmfProject`](../../repository-clientkit-emf/src/main/java/com/humanfactor/emf/repository/clientkit/emf/EmfProject.java)
  (the recorded model and the `ProjectSpace` pending list stay in lock-step), and installs a
  `NotificationChangeRecorder`. Edits are then pure EMF (`eSet`, `EcoreUtil.create` + containment). The commit/rebase
  loop is the harness's own (`PreferLocalPolicy` on `REJECTED`); the recorder is **suspended** while an `update()`
  applies an incoming span, so replaying the merged history onto the live resource is not echoed back as new local
  edits.
- **What it proves.** Two clients edit offline with an overlapping collision (both set the same `Node.name`, both set
  the same single reference, both add the same target to the same multi-valued reference), each add non-conflicting
  edits and a fresh element, then sync and drain. Both clients' EMF models — re-mapped to neutral `Project`s — equal
  the server head, the created elements reached head, and all the oracle checks pass: referential integrity, reference
  uniqueness, serial-replay reproduces head, and the whole accepted history (merge commits included) reverses cleanly
  to base. So the EMF-recorded path inherits the finding-#1/#2b/#3/#4 correctness end to end — attributes, single
  references, and multi-valued references alike.
- **The multi-valued-reference impedance is resolved (finding #4).** An earlier cut drove references through the EMF
  path as *single* references only, because the neutral model then embraced *duplicate* reference values while EMF
  `EReference`s are unique-constrained (`isUnique()`), so replaying a merge's neutral multi-reference add onto a *live*
  `EmfProject` tripped EMF's "no duplicates" constraint. That impedance was a symptom of the neutral model being more
  permissive than every metamodel that feeds it. Making **references unique** (finding #4 below) removes it: concurrent
  same-target adds converge by set-union, the merge never synthesizes a duplicate add, and the multi-reference case now
  runs through the same live write-through path and converges/inverts with no impedance. (One *separate* write-through
  concern remains for **bidirectional** multi-references — EMF auto-maintains the opposite while the neutral op stream
  also carries an explicit opposite-side add, so replaying both double-adds the opposite. That is an
  opposite-maintenance concern, not a uniqueness one; the multi-reference realization here uses a plain reference with
  no opposite to isolate uniqueness, and the bidirectional-opposite case is a scoped follow-on.)

### The real-thread contention realization (3b)

The logical scheduler (3a) interleaves *client steps* one at a time on a single JVM thread — deterministic, replayable,
shrinkable, and where the correctness bugs above were found. Sub-option **3b** is the complement: the same full-catalog
`ClientActor`s, each on its **own thread**, with a `CyclicBarrier` lining them up at the top of every round so their
edits and commits fire together and genuinely race — the interleavings the one-step-at-a-time scheduler can never
produce. Built as
[`BarrierRunner`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/BarrierRunner.java),
driven by
[`TortureContentionTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/TortureContentionTest.java)
(modest cases in the normal suite; `-Dvellum.torture=true`-gated soaks). It reuses the exact convergence oracle, so
under real-thread ordering every replica must still drain to the one server head — referentially consistent, references
unique, head reproducible by serial replay, history cleanly reversible. Each actor's edit stream stays a pure function
of the seed; only the *interleaving* is non-deterministic, so a failure prints its seed.

**Finding #5 — an in-process shared server needs atomic requests; the merge did not need fixing.** The first real-thread
run surfaced a convergence violation the single-threaded scheduler passes cleanly: a duplicate reference target
(`[b0, b0]`) at the converged head. The cause was **not** a merge-ordering defect. Tier-A's `RepositoryService`
serializes *writes* through the commit critical section but serves *reads* (`resolve` / `getChanges` during an actor's
rebase) with **no lock**, over an `InMemoryPersistenceProvider` backed by a plain `LinkedHashMap`. A client's rebase is
several independent read calls; a peer's commit landing between them lets the rebase observe a **torn snapshot** in which
the just-committed target is not yet visible, so the uniqueness trim (`MergeRerecord`, finding #4) misfires and the
redundant add survives. That is an artifact of an *in-process* server — a real client talks to a server over the wire,
which processes each request atomically. Modelling that faithfully — one lock shared by the actors, held across each
client↔server round-trip so a rebase reads one consistent snapshot — makes convergence hold across every seed and both
the modest and gated soaks. The diagnostic value is the point: 3b *distinguished* "a torn in-process read" from "a merge
bug" by showing the violation vanishes under atomic requests while the merge logic is untouched.

**The in-process server now provides the atomicity itself (follow-on, done).** Rather than leave the harness modelling
it, `VersioningEngine` gained a `ReadWriteLock`: a mutation holds the write lock across its append, a read holds the
read lock across its whole ancestor-chain walk, so a concurrent client's rebase reads a consistent snapshot and never a
torn one. Reads share a project's read lock (they still run concurrently); the lock is reentrant with no read→write
upgrade anywhere, and no engine method spans two projects, so it cannot deadlock. It is orthogonal to the per-project
commit coordinator above it. With that in place the harness serialization was **removed** — the `BarrierRunner` actors
now talk to the one shared `RepositoryService` directly, and convergence holds across every seed and both soak tiers,
hammered repeatedly with no flakiness. So 3b both surfaced the gap and validated its fix at the source: a shared
in-process server is now safe for concurrent clients. The lock is **per project** (one `ReadWriteLock` per project id,
with the shared project registry made safe by a synchronized-but-still-ordered map in `InMemoryPersistenceProvider`),
so work on different projects runs fully in parallel and only same-project read-vs-write is ordered — pinned by
`CrossProjectParallelismTest`, where a commit stalled mid-append on one project must not block a commit on another.
(The metamodel/catalog side-tables the service keeps outside the engine are written at provisioning time, not
concurrently with steady-state commits, so they remain out of this lock's scope.)

### The HTTP substrate realization (Tier C)

Tiers A/B run the actors against a `RepositoryService` in the same JVM, so the request/response codecs, the session and
authentication layer, and the HTTP envelopes are all skipped. **Tier C** closes that: the *same* full-catalog
`ClientActor`s and the *same* `LogicalScheduler` plan now run against a real loopback Jetty
[`RepositoryHttpServer`](../../repository-server/src/main/java/com/humanfactor/emf/repository/transport/http/server/RepositoryHttpServer.java)
(bound on port 0), with every actor holding its own
[`RepositoryHttpClient`](../../repository-client/src/main/java/com/humanfactor/emf/repository/transport/http/client/RepositoryHttpClient.java)
— so each checkout/commit/update crosses the wire codecs and its authenticated session. What made this a one-file change
is the **`Backend` seam**
([`Backend`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/Backend.java)):
the two things an actor needs from its server — a checkout (of head, and of a specific version for crash recovery) and
the `RepositoryEndpoint` its `SynchronizationController` drives — behind one interface, with `Backend.forService` (Tier A)
and `Backend.forHttp` (Tier C) as its two realizations. `TortureHarness.bootstrap` takes the substrate as two lambdas
(*how to share the seed*, *which backend actor `i` talks to*) and `runScheduled` is tier-agnostic, so
[`HttpTortureRunner`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/HttpTortureRunner.java)
reuses the exact plan and the exact convergence oracle.

Two facts shape the wiring. First, there is no *unsecured* `RepositoryHttpServer` — it always sits behind a
`SecuredRepositoryService` + `SessionManager` — so a single `torture` user logs in on every client and the seed is shared
*through* a client (making that principal the project's ACL owner); because every actor is the same principal, every
request authorizes uniformly. Second, the **oracle reads the backing `RepositoryService` directly** (it lives in this
JVM behind the secured facade), so convergence is asserted against the true server state without needing a privileged
wire read. The payoff is coverage Tier A structurally cannot give: a codec, session-expiry, or envelope bug shows up
here as a *divergence* under the same oracle that already grades merge correctness — verified across the multi-seed,
adversarial (delete-vs-reference / double-delete reconciled over the wire), and 20-seed soak cases, all green. Because
real socket I/O reintroduces genuine wall-clock non-determinism (connection setup, async completion), this tier is a
**soak**, not a fast unit check: one small always-on case keeps the wire path in the normal suite and the scaled runs are
`-Dvellum.torture=true`-gated, driven by
[`HttpTortureTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/HttpTortureTest.java).

### The JDBC fleet realization (Tier D)

Tiers A–C all run against a *single* server object — even Tier C's wire path terminates at one in-JVM
`RepositoryService`, so its per-project `ReadWriteLock` (the finding-#5 fix) is still what serializes commits.
**Tier D** is the genuinely distributed case: a **fleet of separate `RepositoryService` nodes over one shared H2
datastore**, each with its own engine and its own in-JVM lock, agreeing *only* through the database's
`JdbcCommitCoordinator` / `JdbcCommitTokenStore` / `JdbcLockStore`. Each actor is pinned to its own node
(`actor i → node i % 4`), so a commit an actor makes is coordinated against the others' commits purely at the DB
level — the cross-node commit ordering, lock contention, and exactly-once path a per-JVM map structurally cannot cover.
Built as
[`JdbcTortureRunner`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/JdbcTortureRunner.java),
it **reuses the exact fleet wiring `ConcurrencyInvariantTest` pins** ("extend that, don't reinvent it") and the same
`Backend` seam — so, again, the *only* thing that changes versus Tier A is which node each checkout/commit/update lands
on. The oracle reads node 0 (every node sees the same shared store), so convergence is graded against the true
fleet-wide head.

It offers both schedulers the harness already has:
`runScheduled` drives the deterministic single-threaded [`LogicalScheduler`](#option-3--the-concurrency--interleaving-model)
plan across the fleet — commits are serial but still cross node boundaries and the JDBC coordinator, so a fleet must
still converge to one head (fast and stable, kept always-on); `runContended` drives the real-thread
[`BarrierRunner`](#the-real-thread-contention-realization-3b) across the fleet, so concurrent commits from *different
nodes* genuinely race the shared coordinator and lock store (the headline Tier-D capability — the slowest tier, so its
multi-seed / adversarial / soak cases are `-Dvellum.torture=true`-gated). Both drive
[`JdbcTortureTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/JdbcTortureTest.java),
and both hold — including the adversarial delete-vs-reference / double-delete corpus reconciled while commits race
across nodes. Because the H2 in-memory database is kept alive by `DB_CLOSE_DELAY=-1`, the fleet is `AutoCloseable` and
issues a `SHUTDOWN` on close so a soak of many runs does not accumulate databases.

### The extra oracle layers (INV-1 / algebra axiom / detector agreement)

The [oracle menu](#option-4--the-oracle-what-makes-it-a-test-not-a-load-generator) lists more checks than the headline
convergence one, and they are cheap enough to *layer* rather than test separately. Three that the harness had not yet
folded in are now asserted inside `ConvergenceOracle.assertConverged` — so **every** substrate tier (A–D) and **both**
schedulers (logical and real-thread) get them for free on every run, against the actual operations that run produced:

- **INV-1 — the version chain is well formed.** `assertContiguousHistory` reuses the `ConcurrencyInvariantTest`
  invariant: the accepted history is a contiguous, single-parent chain with strictly increasing sequence numbers — no
  lost or phantom versions. A run can converge its *replicas* and still have assembled a malformed *history* under
  concurrent commits; this pins the server's linearization itself, which on Tier&nbsp;D is coordinated across nodes.
- **Algebra axiom `(o⁻¹)⁻¹ = o`, per committed operation.** `assertReverseIsDeterministic` asserts reverse-idempotence
  on the *real* linearized operations, not `AlgebraAxiomsTest`'s synthetic samples. It complements the existing
  whole-history reverse-cancellation check: cancellation shows the chain undoes to base; this catches a reverse that is
  forward-faithful but structurally lossy (a dropped index or recorded old-value) on an operation a real workload
  actually generated.
- **Detector self-agreement.** `assertDetectorSelfAgreement` asserts the conflict detector is symmetric
  (`severity(a,b) == severity(b,a)`) and that its fast reservation path agrees with the authoritative
  `FineGrainedConflictStrategy` — per pair, and as a set over whole lists — on each run's operations. It is a pure
  algebraic property of the detector (it holds for any op set), so it is bounded to a **seed-fixed prefix** (64 ops) to
  keep the O(n²) pairing cheap even on a large soak, while a failure still reproduces from the seed. (The detector's own
  inverted-index-vs-brute-force identity stays pinned inside the core module, where that package-private reference
  method is visible; the harness asserts the cross-strategy agreement it *can* reach.)

All three held immediately across every tier and the adversarial / EMF-driven / crash paths — no new defect surfaced —
so their value here is standing regression pressure: any future change that breaks the version-chain shape, an
operation's reverse fidelity, or the detector's fast-path agreement now fails a torture run rather than slipping past
convergence.

- **Flakiness** is the enemy of a torture suite that runs in CI. Keep the correctness engine wall-clock-free and
  daemon-free; the async tiers are opt-in and separately gated.
- **Non-determinism sources to close:** random `ModelElementId`s, `HashMap` iteration order, background heartbeats /
  pollers, real timers.
- **Distinguish genuine bugs from policy.** `unordered` / join declarations legitimately suppress conflicts; grade
  against the configured policy.
- **Soak-specific failure modes** (leaks, unbounded pending logs, snapshot growth) need a long-duration mode with
  memory/size assertions, separate from the fast correctness loop.
- **The `ControllerSyncGateway` HTTP-typing caveat** (Option 1) — drive `SynchronizationController` directly in Tier
  A.
- **Correctness ≠ performance.** The `-Dvellum.bench` classes already own throughput/latency; this harness owns
  correctness-under-chaos. Keep the two tiers and their gating properties separate.
