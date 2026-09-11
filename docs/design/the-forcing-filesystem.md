# The forcing filesystem

*Making a database durable from underneath, what that can and cannot mean, and the precondition that decides
whether it works at all.*

H2 issues no `fsync` while committing, at any `WRITE_DELAY` — measured in
[`H2PowerLossDurabilityTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/durability/H2PowerLossDurabilityTest.java),
and the reason [deployment-sizing-and-tuning.md](deployment-sizing-and-tuning.md) §3 now separates process-crash
durability from power-loss durability. This note is about the remedy that does not involve changing engine:
bind a filesystem underneath H2 that forces on its behalf.

It works. This is the design layer under that result — why it was not obvious that it would, and what shipping
one would actually take.

---

## 1. There is only one thing a forcing filesystem can be

H2 reaches its store through a pluggable `FilePath` SPI, so a filesystem can be interposed without touching H2.
What that filesystem sees is **bytes at offsets**. It does not see a commit, a transaction, or a chunk
boundary — it cannot, because those are concepts one layer up.

So "force on commit" is not available. The only policy expressible at this seam is **fsync after every write**:
the strongest durability a filesystem can impose on a database that is not asking for it, and the bluntest.

> A layer that cannot see transactions cannot be selective about them. Interposing below the abstraction buys
> you a guarantee and costs you every opportunity to apply it sparingly.

## 2. Why "strongest" was not obviously "sufficient"

The tempting inference is that forcing every write trivially solves durability: every byte is on disk the
moment it is written, so nothing can be lost. That inference is wrong, and the reason is worth stating
carefully because it is the whole question this had to answer.

**Durable bytes are not a recoverable database.** A power cut lands *somewhere*. If it lands with a chunk
half-appended, or with a chunk complete but the store header not yet pointing at it, then forcing every write
has made that partial state **durable rather than absent**. A database that would have recovered by never
having seen the partial write now has to recover having seen it.

So forcing from below does not remove the failure. It changes which failure you get:

| | Without forcing | With forcing |
|---|---|---|
| What is on disk after a cut | Whatever H2 last flushed for its own reasons | Exactly what H2 had written |
| Acknowledged commits present | No — measured as total loss | Yes, **if** the store can recover from that point |

The condition in that last cell is the design's real precondition:

> **Forcing from below is an improvement only if the layer above can recover from every prefix of its own
> writes.** Otherwise you have replaced a small number of recoverable states with a large number of durable
> unrecoverable ones.

## 3. What the sweep actually established

The [measurement](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/durability/ForcingFilesystemDurabilityTest.java)
cuts power at **every write position** in the workload — 61 positions, each a fresh database, each catching H2
at a different point: mid-chunk, between chunk and header, during a shrink.

| | |
|---|---|
| Positions swept | 61, all fired |
| Positions with an acknowledged commit at stake | 35 |
| **Forced: positions losing acknowledged data** | **0** |
| **Unforced: positions losing acknowledged data** | **37** |

The forced column alone would be an outcome. Read against the unforced column it is a *mechanism*: the same cut,
at the same positions, destroys the unforced store 37 times, so the cut discriminates and the zero is a result
rather than an absence.

And the sweep is not really testing the filesystem — the filesystem is three lines of promotion. **It is testing
§2's precondition.** Every one of those 61 positions is a prefix of MVStore's write sequence, and H2 recovered
cleanly to the acknowledged point from all of them. That says MVStore's own crash-consistency was sound the
whole time, and what it was missing was only the flush.

That is the useful generalisation: a forcing filesystem is a reasonable remedy **for a store that is already
crash-consistent and merely unflushed**. For a store that is not, it would make things worse, and the sweep is
how you find out which one you have.

## 4. The client half answered this question years ago

`DurablePendingLog` — the client's offline write-ahead log — faces exactly this trade-off and names both sides:

- **sync-each** — `force` after every append, so each recorded operation survives a power loss before `append`
  returns. Correct, and every record pays an fsync (**~1 ms**), so an offline edit burst is fsync-bound.
- **group-commit** — `append` only *writes*, which is durable across a process restart; the fsync batches into
  an explicit `flush`. One fsync amortized over many records, and **the window a power cut can drop is bounded
  by how often the caller flushes.**

It also handles the §2 precondition explicitly: a torn final record is discarded on recovery, never
half-applied, so the log is recoverable from any prefix by construction.

The asymmetry is the finding. **The client half asked the question, took a position, and wrote the cost down.
The server half never asked it** — and the sizing guide's `WRITE_DELAY=0` rule reads like an answer while
buying only the weaker of the two guarantees.

## 5. The cost, in numbers that mean something

Measured: **~3.2 fsyncs per acknowledged commit** (68 fsyncs across 21 commits, schema creation included).

Taking the client's own ~1 ms figure for an fsync, that is roughly **3 ms of sync per commit** — a floor on
commit latency, not a throughput tax that batching hides. For comparison, PostgreSQL's `synchronous_commit`
costs about one WAL sync per commit for the same guarantee, so forcing every write is roughly three times less
efficient at buying the same thing. That is the price of not being able to see a transaction boundary (§1).

**Group commit is the obvious lever and it is not available here**, for the same reason: batching requires
knowing where a commit ends. A filesystem could batch on a timer, but a timer-bounded loss window is exactly
what `WRITE_DELAY` already is, and it is what this exists to escape.

## 6. What shipping one took

**It is built.** `repository-h2` supplies `H2ForcingFileSystem` and a `StorageDurability` provider; a deployment
turns it on with `vellum.db.force-writes=true`. These were the parts that were not free:

- **Registration is a JVM-wide static.** `FilePath.register` mutates a global registry. Bounded by making the
  scheme opt-in *per URL* rather than a blanket interception: registering it changes nothing until a URL asks
  for it, so an embedded host that shares its JVM is not silently affected.
- **H2 had to stay out of `repository-server`.** Interposing on `FilePath` means compiling against H2, and the
  server module carries H2 at *runtime* scope on purpose, because it also serves PostgreSQL. So the seam is a
  `StorageDurability` SPI in the server and the implementation is a separate module found by `ServiceLoader` —
  the same shape the Hessian transport uses. **Privileging one engine at compile time is how a portability
  claim quietly stops being true**, and this is the change that would have done it.
- **Absence had to be an error.** A node configured for forced writes with no provider on the classpath
  refuses to start. Falling back to unforced would give the operator the configuration they explicitly
  configured against, and the first evidence would be a power cut. *A durability setting that can be silently
  ignored is worse than one that does not exist,* because it also removes the reason to look.
- **The scheme lives in the URL.** `jdbc:h2:file:forcing:/path/db;WRITE_DELAY=0` is operator-visible
  configuration, which means every documented URL acquires a second token it must carry. There is already a
  guard asserting that every file-backed H2 URL in the documentation carries `;WRITE_DELAY=0`; a second
  mandatory token wants the same treatment, or the documentation drifts into recommending the weaker
  configuration.

  > That is not hypothetical, and the demonstration cost nothing. The first draft of this very bullet wrote the
  > URL as `jdbc:h2:file:forcing:/path/db` — no `WRITE_DELAY=0` — and `SizingGuideTest` failed the build on it.
  > **A paragraph warning that the documentation would drift to the weaker configuration drifted to the weaker
  > configuration**, and the only reason it did not ship is that this one token already has a guard behind it.
  > The argument for giving the second token one is the paragraph you are reading.
- **It does not replace `WRITE_DELAY=0`.** The two are orthogonal: `WRITE_DELAY` governs when H2 hands bytes to
  the filesystem, the forcing layer governs what the filesystem does with them. Forcing a store that is still
  buffering writes internally just syncs less, later.
- **Decide sync-each or nothing, explicitly.** §5 rules out group commit at this seam, so the shipped
  filesystem forces on every write and says so.

### Verified as the shipped class, not as the idea

The design sweep in §3 used the harness's own forcing — three lines written for the experiment. That answers
the design question and says nothing about the code a deployment runs, so the shipped class is driven through
the same sweep, stacked over the power-cut model (`jdbc:h2:file:vellumsync:powercut:/path;WRITE_DELAY=0`, since
H2's schemes nest). **61 positions, 34 with a commit at stake, 0 losses against 37 unforced, 2,013 real forced writes.**

That arrangement is harsher than the design sweep, not gentler: the cut fires inside the model's `write`, which
is *before* the production layer gets to force it, so every cut lands between a write and its fsync.

## 7. What it still does not buy

The model promotes bytes rather than issuing a real `fsync`, so what was verified is **ordering** — did the
bytes cross the line before the cut — and not the behaviour of a device whose write cache acknowledges a flush
it has not performed. Against such a disk, a forcing filesystem is exactly as wrong as anything else.

It also cannot **tear a page**. Real hardware can leave a half-written 4 KB block; MVStore carries checksums and
would be expected to detect one, and that expectation is untested here.

Both make this an **optimistic** model. It can prove that a configuration loses acknowledged data — and it did,
37 times. It cannot certify that one does not. That asymmetry is the right way round for the question, and it
bounds what the green run means.

## 8. If you are building one

1. **Test the precondition, not the mechanism.** The filesystem is trivial; whether the store above it recovers
   from every prefix is the whole question. Sweep the cut position — one cut proves nothing.
2. **Run both arms at every position.** A forced result is only meaningful against an unforced one that
   actually loses.
3. **Count syncs per commit before you time anything.** The count is portable; the milliseconds belong to a
   particular disk.
4. **Do not expect group commit.** The seam cannot see a commit boundary, and a timer is the thing you are
   escaping.
5. **Treat the URL token as documentation surface**, and guard it the way `WRITE_DELAY=0` is guarded.
6. **Say what the model does not cover.** Lying caches and torn pages are outside it, and a durability claim
   that does not name its own boundary is the failure this whole line of work exists to correct.
