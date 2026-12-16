# Adding a backend database

*What it actually costs to support another SQL engine, written while answering "could we use SQLite?" — and
what answering that question found.*

Vellum's store is a `PersistenceProvider` over plain `java.sql`. That sounds like engine independence and it is
most of the way there. This note is about the rest of the way: which parts of the design are portable by
construction, which parts are portable only because nothing has checked, and what a third engine costs.

---

## 1. The question that frames every other one: which profile

An engine is not added to "Vellum". It is added to one of two deployment profiles, and they have different
requirements.

| Profile | What coordinates writers | What an engine must provide |
|---|---|---|
| **Fleet** — many nodes, one store | `JdbcCommitCoordinator`, holding a `SELECT … FOR UPDATE` row lock on a per-project latch row | Row-level locking, reachable over a network |
| **Embedded** — one node, local file | The same coordinator, degenerately | Durability, and a transaction that can serialize writers |

The row lock is what makes **different projects commit in parallel** while the same project serializes — the
property the sizing guidance rests on. An engine whose write lock is database-wide rather than row-level does
not merely perform worse in the fleet profile; it silently converts per-project serialization into global
serialization.

> **A coordination abstraction hides which of its guarantees were the engine's.** `CommitCoordinator` looks like
> it owns the isolation. Half of it is `FOR UPDATE` semantics on loan.

So the first decision about any candidate is not "is it durable" but "which profile is it for", and the answer
should be written down before any code moves.

## 2. What is already portable, and it is the expensive part

Three things were done right and are the reason this is a tractable change at all.

- **One file owns DDL.** All 25 tables live in `VellumSchema`, and `SchemaSourceOfTruthTest` fails the build if
  a `CREATE TABLE` appears in any other production file. Retrofitting that would be the hard part of multi-engine
  support; it is already done.
- **No dialect abstraction to unpick.** There is no `Dialect` type anywhere in the server's main sources. That
  is not an omission to fix so much as a clean slate: a seam can be introduced where it is actually needed
  rather than discovered in fifty places.
- **The DML surface is tiny.** Sweeping the whole server for engine-specific statement syntax turns up **three**
  statements, and one of them (`LIMIT ?`) every candidate accepts.

## 3. What is portable only because nothing has checked

`SchemaDialectPortabilityTest` exists because a live PostgreSQL run found that **7 of 29 tables could not be
created at all** — `BLOB` and `AUTO_INCREMENT`, both valid on H2, both rejected by PostgreSQL, both invisible to
a test suite that builds every schema on H2. Its own summary is the sentence to keep:

> A dependency and a build profile are not coverage.

That is still the situation, one layer along. The numbers:

| | Count |
|---|---|
| Test files hard-coding `jdbc:h2:` | 70 |
| Files importing `org.h2` | 67 |
| Test classes that run against PostgreSQL | **1** — a latency benchmark (four more since, run by the `postgres-dialect` job in `supply-chain.yml`: `PostgresStoreIntegrationTest`, `PostgresPartitionedReadIntegrationTest`, `PostgresCachedPartitionedReadIntegrationTest`, `PostgresVersionsStoreTest`) |

So "Vellum supports two engines" is, in standing-verification terms, one engine plus a text denylist. The
29-table create-against-Postgres exercise was a one-off; what runs on every build is a scan for known-bad *type
names* in one file.

**Adding a third engine to that structure adds a third thing nothing continuously checks.** That is the real
cost of this change, and it is not the driver, the JNI layer, or the SQL.

## 4. What that structure missed, found by asking this question

The catalog write path used `MERGE INTO … KEY (…)`. That is H2-only: PostgreSQL's `MERGE` requires
`USING … ON …` and has no `KEY` clause. Publishing a metamodel to the server-wide catalog, and resolving one by
namespace, therefore could not work on a PostgreSQL deployment — for a repository that ships a PostgreSQL driver
and a `postgres-it` profile.

Three things make it worth more than its two-line fix.

**It was in DML, and the guard scans DDL.** `SchemaDialectPortabilityTest` reads `VellumSchema.java` and looks
for unportable *types*, because that is where the PostgreSQL breakage had been. Its scope is exactly right for
what it was built for and could never have seen a statement in another file.

> **A guard's scope is a claim, and it is the claim least likely to be re-read.** This one's scope said *types
> in the schema file*; the sentence people took from its green was *Vellum's SQL is portable*. A passing scan of
> the wrong population looks exactly like a passing scan of the right one.

**It failed differently from the defect it resembles.** Unportable DDL fails at boot, loudly, on the first
`CREATE TABLE`. Unportable DML fails on the one request that runs the statement — so a PostgreSQL deployment
would have started clean, served commits, checkouts and history correctly, and broken only when somebody
published a metamodel to the catalog.

**It was the second time this exact path broke.** Its own javadoc already records the first: these four methods
had no JDBC implementation at all, so a durable node accepted a publish and returned `""` instead of a hash,
because *"every catalog test ran against `InMemoryPersistenceProvider`, the one substrate where the feature
worked."* Same path, same cause — the only substrate under test was the one where it happened to work.

### The fix, and why it is not a fourth syntax

There is **no upsert statement H2, PostgreSQL and SQLite all accept**:

| Syntax | H2 2.x | PostgreSQL | SQLite |
|---|:--:|:--:|:--:|
| `MERGE INTO … KEY (…)` | ✅ | ❌ | ❌ |
| `INSERT … ON CONFLICT … DO UPDATE` | ❌ (`DO NOTHING` only) | ✅ | ✅ |
| `MERGE … USING … ON …` | ✅ | ✅ (15+) | ❌ |

So the catalog now does `UPDATE`, then `INSERT` if it matched nothing — ANSI SQL with no dialect surface, on a
low-traffic catalog where the extra round trip costs nothing. A concurrent publisher that loses the insert race
re-runs the update, which now matches; both orderings converge, because the blob table is content-addressed and
the namespace table is a last-writer-wins pointer, which it already was.

`DmlDialectPortabilityTest` now scans production sources for engine-specific *statements*, as the sibling scan
does for types — including a floor asserting the walk actually reached sources containing SQL, since a green
scan of nothing is the failure this whole family of guards exists to prevent.

## 5. Working the question through: SQLite

Applying the above to the case that prompted it.

**Profile: embedded only.** SQLite has no `FOR UPDATE` and no row-level locking; its write lock is
database-wide. `BEGIN IMMEDIATE` is the idiomatic translation and is semantically adequate for the coordinator,
but it serializes *every project against every other*. In the fleet profile that is not a performance
regression, it is a different system, and a SQLite URL in a fleet configuration should fail at bootstrap rather
than quietly deliver it.

**Three concrete blockers.**

1. `SELECT … FOR UPDATE` — two sites, the commit coordinator and the sync lock store.
2. `GENERATED BY DEFAULT AS IDENTITY` — three tables. SQLite has no identity columns; it wants
   `INTEGER PRIMARY KEY AUTOINCREMENT`.
3. `MERGE INTO … KEY (…)` — fixed above, and it was the shared blocker with PostgreSQL.

The second one deserves its own sentence, because of where it comes from. That spelling is what the DDL denylist
*prescribes* as the portable replacement for `AUTO_INCREMENT`, and the guard's javadoc says the replacements
"were the only spellings **both** engines accepted" — measured against two engines, honestly, and labelled as
such.

> **Every "portable" spelling is portable across the engines it was measured on.** A third engine does not
> extend the denylist; it reopens every row of it.

**One thing works by accident.** `BYTEA` is not a SQLite type, but SQLite is dynamically typed and assigns
affinity by substring: "BYTEA" matches none of the affinity keywords, so it lands on NUMERIC affinity, which
stores a BLOB value unchanged. Correct, and for no reason anybody chose. It needs a round-trip test, not an
assumption — the same standard the `BYTEA` change itself was held to, which was a 64 MB byte-identical
round-trip on both engines before the storage type of every version blob in the product was changed.

**The durability premise was the part to check first, and it has now been checked.** The measurement is
[`H2PowerLossDurabilityTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/durability/H2PowerLossDurabilityTest.java),
and it went against H2: with the store held open, **H2 issues no `fsync` while committing at any
`WRITE_DELAY`**, so a power cut loses every acknowledged commit back to its last internal flush.
`WRITE_DELAY=0` moves bytes to the operating system promptly — which is real, and is exactly what the original
`SIGKILL` probe measured — and it is not a promise about a machine losing power.

That changes the calculus rather than confirming it. The premise for looking at another embedded engine is not
a reputational comparison any more; it is a measured gap in the one Vellum ships.

And SQLite needs the same treatment H2's `WRITE_DELAY` got: WAL mode with `PRAGMA synchronous=FULL`, because the
common `synchronous=NORMAL` in WAL mode can lose recently-committed transactions on power loss — the exact
failure `WRITE_DELAY=0` exists to prevent, wearing a different name.

## 6. Three options, and what each actually buys

**A — A real dialect seam.** A small `SqlDialect` (upsert, identity column, row-lock idiom) with per-engine
bindings, plus a shared JDBC conformance suite parameterised over whichever engines are available, skipping
absent ones but asserting at least one ran. Expensive. The dividend is that "supported" stops being a claim and
becomes a run — and the same suite retroactively covers PostgreSQL, which then had one benchmark and now has four classes in CI besides.

**B — SQLite as a declared embedded-only profile.** Bind the coordinator to a `BEGIN IMMEDIATE` implementation,
translate the three identity columns, and **refuse to assemble a fleet configuration on a SQLite URL**.
Contained, and honest about what it is.

**C — Close the durability measurement first.** ~~Run the power-loss test against H2 at `WRITE_DELAY=0`.~~
**Done.** H2 does not fsync on commit, so the embedded profile has no power-loss durability today. That was the
cheap step and it was worth taking before anything else: it converted the question from "is SQLite better?" to
"the current engine loses acknowledged commits on power loss — what do we want instead?", which is a different
decision with different options.

**C is done; B is now motivated.** The recommendation before the measurement was *C then B, and A only if C
fails*. C failed, in the sense that mattered: there is a real gap, not a reputational one. So B is worth
building, with one addition the measurement suggests — whatever engine goes in, **assert the fsync**, because
the whole reason this went unnoticed is that no test could see one. A remains a bigger change than it looks,
and is worth its cost once there is a second engine anybody actually runs.

A fourth option is now on the table that was not before, and it has since been **measured**: **keep H2 and make
it flush.** No `WRITE_DELAY` setting does it, but H2 exposes its store through the same `FilePath` SPI the
power-loss measurement is built on, so a deployment can bind a filesystem that forces underneath it.

A `FilePath` layer sees bytes, not transactions, so the only thing it can do is fsync after *every* write — the
strongest durability a filesystem can impose on a database that is not asking for it. The open question was
whether strongest is *sufficient*, because **durable bytes are not a recoverable database**: a cut can land with
a chunk half-appended or a header not yet pointing at it, and forcing every write makes that partial state
durable rather than absent.

It is sufficient. Measured in
[`ForcingFilesystemDurabilityTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/durability/ForcingFilesystemDurabilityTest.java),
sweeping the cut across **every write position** in the workload rather than one:

| | |
|---|---|
| Cut positions swept (every write) | 61 — all fired |
| Positions with an acknowledged commit at stake | 35 |
| **Forced: positions losing acknowledged data** | **0** |
| **Unforced: positions losing acknowledged data** | **37** |
| Cost | **~3.2 fsyncs per acknowledged commit** |

The unforced column is what makes the forced column mean anything: the same cut, at the same positions, destroys
the unforced store 37 times. H2 recovers cleanly to the acknowledged point every time the bytes were there,
which says MVStore's own crash-consistency is sound and that what it was missing was only the flush.

**What this does not show.** The model promotes bytes rather than performing a real `fsync`, so it tests the
*ordering* — did the bytes cross the line before the cut — and not a device whose write cache lies about a
completed flush. It cannot tear a page, so MVStore's checksums are untested here. The cost is counted in syncs
rather than timed, because syncs-per-commit is the portable half: what that becomes on a given disk is a
multiplication anybody can do.

**It is now built** — `repository-h2`, behind `vellum.db.force-writes=true`, and driven through the same
61-position sweep as the shipped class rather than as an idea. See
[the-forcing-filesystem.md](the-forcing-filesystem.md). That changes the standing of option B: SQLite was
attractive because the embedded profile had no power-loss durability, and it now has some.

## 7. If you are adding an engine

1. **Name the profile first.** Fleet or embedded. Write it down; it decides everything else.
2. **Re-measure the denylists, do not extend them.** Both of them were verified against the engines that existed
   at the time, and both say so.
3. **Expect the DML to fail later than the DDL.** A schema breaks at boot; a statement breaks on the one request
   that runs it, which may be a feature nobody exercises in staging.
4. **Add the engine to something that runs.** A driver dependency and a build profile are not coverage — that
   sentence has now been earned twice here, one layer apart.
5. **Hold durability to the standard the last one was held to** — which is now higher than it was. A
   byte-identical round-trip, a kill test, *and* a power-cut test, because the first two cannot see the
   difference between a write and a flush.
6. **Fail at bootstrap on a configuration the engine cannot honour**, rather than delivering a weaker guarantee
   under the same API.
