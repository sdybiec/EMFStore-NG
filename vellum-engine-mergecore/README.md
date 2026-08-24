# vellum-engine-mergecore — the merge + sync engine as a JS bundle (J2CL)

**ADR 0015 phase 2.6 — the bounded J2CL port, driven to a real JavaScript bundle.** This module transpiles the
actual, server-validated **merge core and offline-sync engine** of `repository-core` + `repository-client` — the same
Java 17 source the desktop and CLI compile — to JavaScript with the KIE J2CL plugin. It is the concrete proof of the
whole ADR-0015 bet: the parity-critical merge/conflict/operation code **and** the `ProjectSpace` +
`SynchronizationController` offline-edit → reconcile loop run in the browser *by construction*, not via a hand-written
port.

```bash
mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore package   # BUILD SUCCESS, ~10s
```

Output: `target/vellum-engine-mergecore-*/…/sources/com/humanfactor/emf/repository/**/*.impl.java.js` — including
`merge/Merger`, `conflict/OppositeReservations` (its Java-17 `record Claim` transpiled **directly**, no down-levelling),
`transport/WireCodec`, `model/ModelElementId`, the `client/ProjectSpace` + `client/SynchronizationController` sync
engine, `client/ChangeRecorder`/`ApiChangeRecorder`/`SyncResults`, `editsession/EditSessionSpace`/`ViewCommand`, and the
exported `MergeCoreBundle` entrypoint. **167 real `repository-core` / `repository-client` classes → JS.**

## How it stays honest (no fork of the core)

J2CL transpiles whole modules, and `repository-core` mixes the client merge code with server code (JDBC, `java.net.http`,
crypto, SLF4J) that J2CL can't emulate — and the KIE `build` goal has no source-exclude knob. So this module does **not**
depend on `repository-core` as a transpiled module. Instead it **copies exactly the browser-safe closure** into a
generated source root (`target/browser-src`, a build artifact) and transpiles that self-contained set:

- **Copied (the closure):** from `repository-core` — `merge` / `conflict` / `operation` / `model` / `change` /
  `version` / `editsession` / `validate`, plus the top-level `transport` (`WireCodec`, `Json`, …) and `api`
  value/exception types, `protocol/CommitToken`, and the `GwtIncompatible` marker; from `repository-client` — the
  `client` package (`ProjectSpace`, `SynchronizationController`, `ChangeRecorder`, `ConflictDetection`, `SyncResults`,
  the portable `PendingLog` seam …).
- **Not copied:** `server`-adjacent packages (`config`, `security`, `crypto`, `logging`, `tracing`, `protocol` bar
  `CommitToken`, `resilience`, `integrity`, `event`, `api/admin|backup|quota`, `transport/http`), the merge **audit
  cluster** (`MergeAuditExport` & co., the only `MessageDigest` user), `client/RealtimeSynchronizer` (thread-based),
  and the `client/workspace` façade (`WorkspaceSdk`, `ServerConnection`, credentials, directory, exchange) — those are
  online/host concerns already served by `@vellum/client` (phase 1), not part of the offline sync *engine*.
- **Stripped, not excluded:** the filesystem durability impls (`FilePendingLog`, `DurablePendingLog`, `Header`) and
  `ProjectSpace`'s own `enableDurability(Path)` / `recover(Path,…)` overloads are marked **`@GwtIncompatible`** — javac
  compiles them (the JDK has `java.nio.file`), and J2CL strips them (and their imports) before emitting JS. This is the
  idiomatic way to keep host-only members on an otherwise browser-safe class; the browser reaches the same
  `PendingLog` seam through the OPFS store instead.

The real sources in `repository-core` / `repository-client` remain the single source of truth; nothing is forked or moved.

## The bounded port, itemised

Adopting the KIE `org.kie.j2cl.tools:j2cl-maven-plugin` `0.23.8` (transpiler `v20260527-1`) cleared the Java-17 language
wall for free (exit (a)). The **`BUNDLE_JAR` transpile** (per-class JS emit) then needed only these behaviour-preserving,
in-place fixes in the shared core:

| Language/JRE gap | Fix (in `repository-core`, behaviour-preserving) | Sites |
| --- | --- | --- |
| `Stream.toList()` (Java 16) | `.collect(Collectors.toList())`, kept immutable via `Collections.unmodifiableList` where returned | `Merger`, `ConflictResult`, `CreateDeleteOperation`, `editsession/ViewCommand` |
| `String.format("\\u%04x", …)` | manual 4-digit hex via `Integer.toHexString` | `Json` |
| `MessageDigest` | n/a — confined to the excluded audit cluster | (scoped out) |
| host-only `Path` members | `@GwtIncompatible` (stripped by J2CL, no-op on the JVM) | `ProjectSpace` + `FilePendingLog`/`DurablePendingLog`/`Header` |

Every edit is in-place in the shared core (they compile and behave identically for the desktop/server build — verified
by `repository-core`'s 260 tests and `repository-client`'s suite staying green), so there is **no parallel source set
and no sync tax** — the exit-(a) payoff over exit (b).

## Transpile vs. run — the honest gap before the parity gate

**`BUNDLE_JAR` transpiles the closure but does not fully *link* it.** Emitting a runnable, optimized bundle (Closure
`ADVANCED`, which the parity gate loads) does full reference resolution, and it surfaces gaps `BUNDLE_JAR` tolerates —
because `BUNDLE_JAR` only needs a referenced JRE namespace *forward-declared*, while `ADVANCED` needs it *provided*. The
`ADVANCED` link revealed that the KIE JRE (`jre-v20260527-1.jar`) **does not emulate `java.time.Instant` or
`java.util.UUID`** — an isolated one-class probe fails identically, so this is the emulation, not our code. (This
corrects an earlier note in this file that said a probe *confirmed* those were emulated; that probe only proved they
*transpile* under `BUNDLE_JAR`, not that they link or run.) `Instant` is threaded through the merge core
(`Merger`/`Decision`/`LogMessage`/`WireCodec` commit-time metadata) and `UUID` through id minting
(`ModelElementId.create` / `CommitToken.create`), plus a few host classes are still over-included
(`transport/{EmbeddedServerProvider,RemoteEndpointProvider,ServerExchange,Tls}`, `InMemoryModelElement`'s `readObject`,
`ProjectSpace`'s `CopyOnWriteArrayList`).

So **the parity-gate adapter is ready but the gate cannot run against the engine yet.** The transpiled `MergeCoreBundle`
exposes a `mergeJson(base, local, incoming, policy)` entry that mirrors the Java `MergeParityFixtures.buildFixture` step
for step (decode → apply local → merge → encode), which the JS runner (`vellum-client-web`'s `runMergeParity`) will call.
Making it *executable* — and thus actually running the gate — is the next slice: provide/port a J2CL `java.time`
emulation (or refactor the merge core's timestamps to epoch-millis `long`), add a browser id seam for `UUID` (or
`@GwtIncompatible` the `create()` paths, which the fixtures never hit), `@GwtIncompatible` the serialization/concurrency
members, and drop the host transport classes from the closure — then the `ADVANCED` bundle links and the gate runs.

## Scope achieved, and what's next

This bundles the parity-critical **merge/conflict/operation/model/wire** core **and** the offline-sync **engine**
(`ProjectSpace` + `SynchronizationController` + `ChangeRecorder`/`ConflictDetection`/`SyncResults` over the portable
`PendingLog` / `RepositoryEndpoint` seams) — the full offline-edit → record → reconcile loop. It deliberately does
**not** include the `client/workspace` façade (`WorkspaceSdk`, `ServerConnection`, credentials, directory, exchange):
those are the online connection/catalog/auth concerns already covered by `@vellum/client`, not the engine. The
remaining phase-2 steps are: **close the `ADVANCED`-link gap** (the `java.time`/`UUID` emulation above) so the engine is
*runnable*; **run the merge-algebra parity gate (2.8)** against the linked `Merger` via the `mergeJson` adapter; and wire
`VellumEngine`'s seam bridges (`vellum-engine-web`) onto the bundle inside the Web Worker.

`target/` is git-ignored; re-run the command above to regenerate.
