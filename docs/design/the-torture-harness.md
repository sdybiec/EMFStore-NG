# The torture harness

*For anyone reading a torture failure, and for anyone adding a fault, a substrate or an oracle layer to it.*

[The design note](offline-torture-test-harness.md) records how this harness was chosen — six options, and what
each realization found while it was being built. This is the companion for using it: what a run actually
consists of, what the oracle will and will not tell you, what to do with a red, and where the harness is honest
about the faults it cannot produce.

The one enabling fact, restated because everything below rests on it: **a run is a pure function of its seed.**
No wall clocks, no ambient randomness, no `Instant.now()` in a decision. The schedule, the edit targets, every
fault draw — all of it comes out of one `long`. That is what makes a failure something you can hand to someone
else.

---

## 1. What a run is

A `ScenarioSpec` and a seed. The spec is a record of eleven fields, and reading it is the fastest way to
understand what the harness models:

| Field | What it varies |
|---|---|
| `clients`, `rounds`, `editsPerRound`, `books` | Size — actors, schedule length, edits per step, model size |
| `syncProbability` | **The offline axis.** Below 1.0 an actor skips its sync and stays divergent across rounds |
| `adversarial` | Actors delete and reference a small shared pool, so runs produce delete-vs-reference and double-delete collisions |
| `crashProbability` | The actor quits between steps; its workspace is rebuilt from its durable pending log |
| `powerCutProbability` | Given a crash, the chance it happens *inside* a durable write sequence instead |
| `nodeDeathProbability` | The actor's **server** stops mid-request while its neighbours carry on |
| `lostAnswerProbability` | A commit that succeeds without the client hearing so |
| `seed` | Everything above's draws |

The default is small and fast on purpose — 4 clients, 12 rounds, 6 edits, 40 books, sync at 0.6, non-adversarial,
no faults — because most of the suite is not a soak.

**Fifty-two test methods live in the torture package and only eighteen are behind the gate.** The
deterministic single-seed cases run in every ordinary build; `-Dvellum.torture=true` adds the soaks:

```sh
mvn -pl repository-integration-tests -am test -Dvellum.torture=true
```

Budget about five minutes, almost all of it one class: the HTTP tier is 258 s and the whole rest is under 40.

## 2. Two runners, because they cannot find the same bugs

**`LogicalScheduler`** plans the entire run up front as a flat list of steps, then executes them one at a time.
Being a pure function of the seed is what makes a run replayable *and* shrinkable. Each round visits actors in a
seed-shuffled order, so no actor is perpetually first to the head.

**`BarrierRunner`** gives every actor its own thread and lines them up on a `CyclicBarrier` at the top of each
round, so their commits genuinely race the server's commit coordinator.

> The logical scheduler runs one step at a time and therefore *cannot* produce a lost-update or rebase-storm
> interleaving. The barrier runner can, and it is the only thing here that can.

That is the trade, and it is the reason both exist rather than one being an improved version of the other: the
scheduler buys reproducibility and gives up the interleavings that need true simultaneity. A finding from the
real-thread runner is a finding you may not be able to replay from a seed.

## 3. The oracle: eight layers, and what each one is for

A load generator produces load. What makes this a test is that after every run, eight independent things must
hold:

| Layer | Asserts |
|---|---|
| **Convergence** | Every actor's project equals a fresh checkout of head. The headline |
| **Contiguous history** | The version chain is a single-parent contiguous chain — no lost update |
| **Serial replay** | Replaying the accepted change packages in version order onto the base reproduces head |
| **Reverse cancellation** | Replaying history backwards from head returns the base, byte-identical |
| **Reverse determinism** | The algebra axiom: an operation's reverse's reverse is the operation |
| **Detector self-agreement** | Conflict detection is symmetric, and the pairwise and reservation-indexed strategies agree |
| **Referential integrity** | No reference names an element that is not there |
| **Reference uniqueness** | No element is referenced twice where it must not be |

Read them as a stack rather than a list. Convergence alone says the clients agree; it does not say they agree on
*the right thing*. Serial replay is the independent reference: the server linearizes commits, so the answer is
computable a second way, and comparing the distributed run to that computation is what turns "everyone agrees"
into "everyone is correct". The last two exist because the harness found integrity defects that convergence was
blind to — every client converged, on a state containing a dangling reference.

## 4. Four substrates, one actor — and a fifth axis that is not a substrate

The same actors and the same scenario run behind a one-interface `Backend` seam: a checkout, a versioned checkout
(the crash-recovery fetch), and the endpoint the actor commits through.

| Tier | Substrate | Adds |
|---|---|---|
| **A** | In-process `RepositoryService` | The default engine — fast, deterministic |
| **C** | HTTP/Jetty loopback | The wire codecs and sessions |
| **H** | Hessian | The binary transport, the same seam again |
| **D** | A JDBC fleet, each actor pinned to its own node over one shared H2 | Cross-node commit ordering, lock contention and exactly-once, agreed only through the database |

Three of those are one static factory each. That is the point of the seam: adding a substrate costs a factory
rather than a rewrite, so "does this scenario also converge over that wire?" is a cheap question. Tier D is the
exception and earns it — its `Backend` is a *mortal node* that can be killed and replaced in its slot, which is
the entire reason it is not the plain in-process factory.

The seam pays a second time on faults. Lost answers are injected by **decorating** whatever `Backend` a run is
using, so that axis is tier-agnostic — it does not need to know which wire it is lying over.

**Tier B is not a substrate; it is a different driver.** Each client makes ordinary EMF edits — `eSet`,
`EcoreUtil.create`, containment — on a live resource with a `NotificationChangeRecorder` installed, which
translates them into the *same* neutral operations onto the same workspace. That makes it a **differential**
test: two drivers must produce operation streams that converge to the same state, so a defect living in the EMF
binding rather than in the merge engine is invisible to every neutral-driver run.

## 5. The faults, and the one the harness refuses to fake

Four fault axes, and they are deliberately not four settings of one knob:

- **A crash** is a clean close *between* logical steps — the application quit.
- **A power cut** arms the durable log to stop existing *partway through* a write sequence, so the process
  disappears inside a canonize, a commit trim or a header update. Only this one can land in the windows where
  durable state is momentarily not a state the code ever intended to leave behind.
- **A node death** is neither: both of those are the client failing, and this is the machine on the other end
  failing while its neighbours carry on.
- **A lost answer** is the case none of the others produce: the request arrived, the server did the work, and the
  reply never came back.

That last one deserves its own paragraph, because it is where the harness earns the most. A client stopped
mid-write and a server stopped mid-commit both leave the client able to work out where it stands. A lost answer
does not — and it is not exotic. It is what every dropped connection, load-balancer timeout and process restart
between accept and reply looks like from the far end. It is also the fault a **retry** is the fix for, which
means a retry is only safe if a retried commit cannot do damage, and until this axis existed nothing exercised
that under the fault that provokes it. The endpoint injects both halves — a request lost before the server saw
it, and one lost after the commit landed — because a client cannot tell them apart, and a scenario that only ever
produced the dangerous half would be testing a client luckier than a real one.

### The refusal

Node death is declared on the `Backend` seam and defaults to off, because only the JDBC fleet has a machine that
can stop while its neighbours carry on. A scenario asking for node deaths on a substrate that has none gets a
**no-op rather than a pretend one**, and the run's own tally is what keeps that honest: a test asserting on node
deaths fails on a substrate that cannot produce them, instead of passing vacuously.

> A fault the harness cannot inject on this substrate is reported as not injected. That is the difference between
> a coverage gap you can see and one you cannot.

There is a second, quieter piece of the same discipline. A new fault axis at probability `0.0` **makes no random
draw at all**, so adding an axis leaves every existing plan byte-identical. Seeds recorded before the axis
existed still replay to the same run. An axis that consumed a draw even when disabled would have silently
invalidated every seed in the tree.

## 6. Reading a failure

The failure you get is large: a soak at 8 clients × 60 rounds × 6 edits, where the actual trigger is a handful of
steps. The route from that to something debuggable:

1. **Take the seed.** It is the whole reproduction. The run is a pure function of it.
2. **Shrink.** `TortureShrinker` greedily reduces clients, then rounds, then edits-per-round to the smallest
   value at which the failure still reproduces, iterating to a fixpoint because shrinking one dimension can
   unlock another. **The seed is held fixed**, so every candidate is itself a fully reproducible run.
3. **Read which oracle layer fired.** They are not interchangeable. Convergence failing means the clients
   disagree. Serial replay failing while convergence holds means they agree on something wrong. Referential
   integrity failing means the merge produced a state no client could have reached alone.
4. **Check the tally.** If the failure needed a fault, confirm the run actually injected it.

The shrinker takes its predicate as an argument rather than hard-wiring "the harness threw", which makes it a
general utility and — more usefully — independently testable against a synthetic failure region. A shrinker that
silently shrinks to the wrong minimum would send you to debug the wrong steps, and that is exactly the kind of
apparatus defect [testing-the-apparatus.md](testing-the-apparatus.md) is about.

The floor is two clients, not one: two is the floor for a concurrency bug, and a single-client failure legitimately
shrinks all the way to one.

## 7. What building it found

Five latent correctness defects, each fixed at its source, with no OT and no CRDT: delete-vs-reference integrity,
value-versus-index fidelity in the operation algebra, merge-commit invertibility, reference uniqueness, and a
torn in-process read.

The last of those is the one worth carrying, because of what it says about diagnosis. The real-thread runner went
red, and the obvious reading was that the merge engine had a race. It did not. **An in-process shared server
needs atomic requests** — the defect was in the harness's own substrate, not the system, and the run's value was
that it *distinguished* a torn read from a merge defect rather than reporting the first thing that fit. That is
the same lesson the benchmark suite learned the expensive way, in
[benchmark-harness-failure-shapes.md](benchmark-harness-failure-shapes.md): when the apparatus goes red, the
apparatus is a live hypothesis.

## 8. One stale claim, left standing

The torture package's own `package-info.java` still describes what it was, not what it is. It calls itself "a
Tier-A skeleton" and lists as *deliberately stubbed follow-on work*: the EMF driver, crash/restart via durability,
the richer operation-type generator, real-thread contention, and the serial-replay reference oracle.

All five exist. Tier B is built and has its own tests; crash and power-cut are two of the four fault axes;
the generator has an adversarial mode; `BarrierRunner` is the real-thread runner; and serial replay is one of the
eight oracle layers.

Recorded here rather than silently corrected, because the shape is the finding: **a package's own documentation
is the one place a stale claim is invisible to everything.** No guard reads it, no test cites it, and it is the
first thing someone opening the package reads. The design note beside it is right and has been kept right;
the javadoc four directories down from it has not.

The browser tier of this harness — the engine-soak tier spine over IndexedDB, OPFS, Web Workers and Web Locks — is a
separate design and lives in [spa-offline-torture-test-harness.md](spa-offline-torture-test-harness.md).
