# vellum-engine-proto — J2CL source-split prototype (exit (b) probe)

**ADR 0015 phase 2.6.** The [first transpile](../vellum-engine-web/README.md#first-transpile--findings) proved the
Maven J2CL toolchain runs here but hits one wall: `j2cl-maven-plugin:0.22.0` parses Java at **`-source 8`** and rejects
the Java 17 language level `repository-core` is written in. Two exits were recorded; this module **probes exit (b)** —
a Java-8 source set for the transpiled subset — by answering one question with a real build:

> Does the *same* J2CL toolchain that rejects the real merge core accept the *same logic* once the Java 17 idioms are
> down-levelled to Java 8?

**Answer: yes.** This self-contained module — a faithful Java-8 rewrite of a representative merge-core slice — **transpiles
green** through `j2cl-maven-plugin:0.22.0` (`BUILD SUCCESS`, ~10s), emitting JavaScript for all 16 classes including the
record-derived `OppositeReservations$Claim` and the pattern-match-derived `OppositeReservations`.

```bash
mvn -Pweb-engine-proto -pl vellum-engine-proto package   # BUILD SUCCESS → target/.../*.impl.java.js
```

The module depends on **nothing** from the reactor (the un-transpilable core is deliberately off its classpath), so it
is not in the default reactor; it is opt-in via the root `web-engine-proto` profile.

## The slice

A real cross-section of the conflict-detection core, chosen because it exercises **all four** blocking idioms and a
representative operation-model pattern-match:

- `OppositeReservations` — the opposite-endpoint reservation of a bidirectional reference edit (attach-vs-detach on the
  same single-valued endpoint is a HARD conflict). Statement-for-statement the real logic.
- `Conflict` / `ConflictResult` / `Severity` / `Reservation` / `Reservations` / `ReservationIndex` — the conflict value
  types and helpers.
- `Operation` + `SingleReferenceOperation` / `MultiReferenceOperation` / `ReferenceMoveOperation` / `CompositeOperation`
  — the minimal operation model the reservation logic pattern-matches against.
- `VellumEngineProto` — a `@JsType` entrypoint that drives the slice end to end, so the transpile compiles the whole
  cluster from a real exported surface.

## Idiom → Java-8 mapping (what the down-level actually is)

Each blocking idiom has a mechanical Java-8 equivalent. Every conversion below is applied in this module and labelled
inline with a `DOWN-LEVEL` comment quoting the original Java 17 form.

| Java 17 idiom (rejected at `-source 8`) | Java-8 equivalent | In this slice |
| --- | --- | --- |
| `record R(A a, B b) {}` | `final class` with fields, canonical ctor, accessors, `equals`/`hashCode`/`toString` | `Conflict`, `OppositeReservations.Claim` |
| `x instanceof T t` (pattern binding) | `x instanceof T` + `T t = (T) x;` | `OppositeReservations.claims` (×3), `ReservationIndex.flatten` |
| `switch (e) { case A -> …; }` (expression/arrow) | classic `switch` statement with `case A:`/`return`/`default` | `Severity.label` |
| `default` + `private` interface method (Java 9) | `default` retained; the `private` helper → package-private `static` | `Reservation.conflictsHard` → `Reservations.isHard` |
| *(JRE, not language)* `Stream.toList()`, `List.of`, `List.copyOf` | explicit loops / `Collections.unmodifiableList(new ArrayList<>(…))` | `ConflictResult`, `ReservationIndex`, the operation classes |

The last row is a **separate axis**: those are library (JRE-emulation) concerns, not language-level ones. The `-source 8`
wall is purely syntactic; J2CL surfaces missing-emulated-API problems later, at link. The prototype sidesteps them so the
result isolates the *language-level* question — but at scale they are a second class of work (e.g. the real
`ModelElementId` mints ids with `UUID`/`MessageDigest`, neither in J2CL's emulated JRE).

## Cost model — what this tells us about doing it for real

**The per-idiom rewrite is mechanical and small.** Each conversion is local and rule-based; an IDE "expand record" plus
find-and-replace does most of it. Nothing in the slice needed a semantic rethink.

**The cost is scale × structure, not cleverness.** Across `repository-core` alone (the transpiled subset also pulls in
the browser-relevant parts of `repository-client`/`repository-clientkit` + `repository-clientkit-jsonld`):

- **81 `record` declarations** in **49 files** — each expands to ~40–50 lines of the boilerplate a record generates for
  free (the first transpile's "32 errors" was only the partial batch J2CL reported before it failed fast; the real total
  is larger).
- **~120 pattern-matching `instanceof` sites** to unbind.
- a handful of switch expressions and private interface methods.
- **219 source files** in scope before exclusions.

**The real tax is architectural, and there is no free option:**

1. **Down-level in place** — rewrite `repository-core` et al. to Java 8. One-time mechanical cost, but it **regresses the
   shared core** the desktop, server, and CLI also compile: no records, no pattern matching, no switch expressions
   anywhere, forever. Undesirable for a modern codebase.
2. **A parallel Java-8 source set** of just the transpiled subset. Keeps the mainline core modern, but creates a
   **duplicate tree that must be kept byte-parity with the Java-17 original** — a standing sync tax on every future merge
   -core change, and exactly the kind of drift the "parity by construction" strategy (why J2CL was chosen over a TS port)
   exists to avoid.

**Recommendation.** Exit (b) is *feasible* — this build proves it — but both of its shapes carry an ongoing cost that
undercuts the "one source of truth" premise. **Exit (a) — a J2CL frontend that accepts Java 17 — is preferable wherever
attainable**, because it needs zero source changes and preserves parity by construction. This prototype's value is to
retire the feasibility question and price exit (b) honestly, so the choice between (a) and (b) is made on evidence:
if a Java-17-capable J2CL is reachable, take it; if not, exit (b) works but budget the parallel-source-set sync tax.

## Reproify

`OppositeReservations$Claim.impl.java.js` and the other 15 classes appear under
`target/vellum-engine-proto-*/vellum-engine-proto/sources/com/humanfactor/emf/repository/web/proto/` after the build —
the concrete proof the down-levelled merge logic became JavaScript. `target/` is git-ignored; re-run the command above to
regenerate.
