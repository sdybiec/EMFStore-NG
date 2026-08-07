# Design notes

Working notes that sit beside [`../EMFStore-NG-Specification.md`](../EMFStore-NG-Specification.md): each takes
one decision, records the options considered, and says what was built. They are grounded in the source tree, so
a note and the code it describes stay in step.

## Client tiers

The spec sorts clients into three tiers by one structural fact — **where the EMF runtime lives** — because that
single choice decides what a client can do (§3.2). These two notes are a pair; read them together.

- **[tier-a-client.md](tier-a-client.md)** — *Building a Tier A client.* The offline, EMF-native tier: the
  reusable **Client Core SDK** (change tracking, ProjectSpace, sync, merge/rerecording, server access) and the
  thin frontends over it (RCP, CLI, IDEs, bots). Covers the six SDK responsibilities and the fork inside each,
  the four `ChangeRecorder` backends (API, notification, command-stack, and the transaction-boundary
  `TransactionalChangeRecorder` — one net composite per committed transaction), and a chooser mapping every
  frontend to its recorder backend and merge policy.
  · [rendered one-page version](rendered/tier-a-client.html) · [live ↗](https://claude.ai/code/artifact/33d36035-d187-439c-8ee2-f362b54a6a66)
- **[tier-bc-client.md](tier-bc-client.md)** — *Building Tier B/C clients.* The connectivity-dependent tiers
  behind the REST/JSON gateway: **Tier C** (read / query / mining / admin — built) as a thin skin over the
  gateway, and **Tier B** (server-hosted browser editing) — what it required and why it was a v1 non-goal,
  since built as an extension (see [tier-b-buildout.md](tier-b-buildout.md)).
  · [rendered one-page version](rendered/tier-bc-client.html) · [live ↗](https://claude.ai/code/artifact/66015d44-518d-4833-857a-27e2562d2edc)
- **[tier-b-buildout.md](tier-b-buildout.md)** — *Tier B build-out (server-hosted editing).* The build order
  and net-new components to bring Tier B up given Tier A: what's reused from the SDK and fleet server, what's
  genuinely new (session multiplex, push channel, thin view), and why the multiplex is proven headless first.
  · [rendered one-page version](rendered/tier-b-buildout.html) · [live ↗](https://claude.ai/code/artifact/601a7699-fff2-487a-a767-2c59b4ca560d)

The Markdown notes are the source of record; the "rendered one-page version" links point at the self-contained
HTML pages committed under [`rendered/`](rendered/) (open them in a browser — laid-out, diagrams, light/dark).
Each also has a "live ↗" link to the same page as an interactive artifact on claude.ai (private by default, so
it opens only for accounts it's been shared with). See [`rendered/README.md`](rendered/README.md) for the full
map of pages to notes and artifacts.

**The through-line — the EMF runtime is the axis:**

| Tier | EMF runtime | What it can do | Offline | Built |
|------|-------------|----------------|---------|-------|
| **A** — full editing clients (JVM) | on the **client** | full edit + local change capture + merge | **yes** | Core SDK + CLI (RCP is the reference frontend) |
| **B** — thin / remote-model clients | on the **server** (session per client) | full edit, browser is a view | no | built as an extension (was a v1 non-goal, §1.2) — see [tier-b-buildout.md](tier-b-buildout.md) |
| **C** — read / query / admin clients | **none** | read, diff, mining, administration — not editing | no | gateway + history/diff + mining + admin console |

Tier A gets true offline because the model is local; the moment the EMF runtime moves off the client (B) or
away entirely (C), offline is gone and the gateway becomes the client's only door in. That one invariant is
what both notes turn on.

## Other notes

- **[server-package-structure.md](server-package-structure.md)** — how the `server` package was decomposed
  from a 72-file catch-all into a five-file service facade over seven cohesive sub-packages
  (`quota`, `persistence`, `commit`, `codec`, `lock`, `snapshot`, `resolver`), the rule for what stays at the
  top level, and how the two-way persistence coupling is kept as explicit back-imports.
- **[transport-package-structure.md](transport-package-structure.md)** — the sibling decomposition: how
  `transport` was split by protocol binding into a five-file shared wire core over `http` and `hessian`, the
  `top ← http ← hessian` dependency DAG, and why the Hessian white-box tests moved with the code rather than
  widening its internals to public.
- **[admin-package-structure.md](admin-package-structure.md)** — the third decomposition: how `admin` was
  split from a 39-file catch-all into a four-file control surface over six operator subsystems (`audit`,
  `retention`, `job`, `health`, `event`, `tenant`), why `audit` was extracted first as the dependency hub, and
  the three package-private test seams whose white-box tests moved with the code.
- **[customizing-conflict-detection.md](customizing-conflict-detection.md)** — adapting conflict detection to
  domain rules via a `FeatureConflictPolicy`: a *relaxed* order-insensitivity rule and a *stricter*
  keyed-uniqueness rule, the latter enforced in two venues (the client merge-time pair rule and the server-side
  `KeyedUniquenessConstraint` over materialized state), the metamodel-derived policy, and the unified sync wiring.
  · [rendered one-page version](rendered/customizing-conflict-detection.html) · [live ↗](https://claude.ai/code/artifact/b314a262-278e-4284-b9bc-0db7d4b98b9f)
- **[reservation-conflict-detection.md](reservation-conflict-detection.md)** — an alternative detection *engine*
  (EMFStore's reservation-map idea): find conflicts by intersecting operation footprints instead of pairwise
  comparison, with the two domain rules expressed as reservation granularity, an O(n) inverted-index candidate
  finder, and an exhaustive oracle proving it bit-identical to the pairwise strategy — now wired into the sync
  path (gate + `Merger`) via `ConflictDetector.reservationBacked`, and generalized to an open `Reservation` +
  `ReservationContributor` vocabulary so new conflict rules are added from outside the core.
  · [rendered one-page version](rendered/reservation-conflict-detection.html) · [live ↗](https://claude.ai/code/artifact/a4c5f521-eb01-4064-a3fc-8dface3a8359)
  · *"Reservation" here* = a **conflict-detection footprint** (what state an operation claims); distinct from the
  **quota reservations** below (the fleet server's two-phase reserve→confirm/cancel accounting) — same word, two
  unrelated subsystems (`conflict` vs `quota`).
- **[persistence-and-fleet-coordination.md](persistence-and-fleet-coordination.md)** — the commit write path,
  fleet coordination, and the checkout read path. (Home of the *other* "reservation": **quota reservations** —
  the two-phase reserve→confirm/cancel that keeps concurrent commits from overrunning a limit — unrelated to the
  conflict-detection reservations above.)
  · [rendered one-page version](rendered/persistence-and-fleet-coordination.html) · [live ↗](https://claude.ai/code/artifact/dc82d92e-0fbb-40c0-838e-ca491ca4e519)
- **[version-format-migration.md](version-format-migration.md)** — how a stored version/snapshot blob's on-disk
  format is versioned (Java-serialization → binary FORMAT_1 → FORMAT_2 + CRC32), how `decode` dispatches and
  fails closed, the golden format-lock, the readers-first flip, and the two migration paths (eager `reencode`,
  lazy opt-in reencode-on-read) that upgrade a store without ever forcing a rewrite before a read.
- **[history-audit-projection.md](history-audit-projection.md)** — a history/audit read-model projection (a
  first CQRS query side).
- **[realtime-pubsub-notifications.md](realtime-pubsub-notifications.md)** — real-time pub/sub for
  version-event delivery.
- **[reserved-structure-metamodel.md](reserved-structure-metamodel.md)** — naming & hierarchy for models within
  a project.
  · [rendered one-page version](rendered/reserved-structure-metamodel.html) · [live ↗](https://claude.ai/code/artifact/67819873-a151-4531-9d52-d6c2b611ee83)
- **[admin-operator-ui.md](admin-operator-ui.md)** — the operator UI over the admin control surface (see also
  [`../admin-control.md`](../admin-control.md)).
- **[production-readiness.md](production-readiness.md)** — production-readiness assessment, with the tracked
  backlog in **[production-readiness-checklist.md](production-readiness-checklist.md)**.
- **[emfstore-test-harvest.md](emfstore-test-harvest.md)** — harvesting EMFStore's client test coverage.
