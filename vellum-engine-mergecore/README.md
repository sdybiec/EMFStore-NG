# vellum-engine-mergecore — the merge core as a JS bundle (J2CL)

**ADR 0015 phase 2.6 — the bounded J2CL port, driven to a real JavaScript bundle.** This module transpiles the
actual, server-validated **merge core of `repository-core`** — the same Java 17 source the desktop and CLI compile —
to JavaScript with the KIE J2CL plugin. It is the concrete proof of the whole ADR-0015 bet: the parity-critical
merge/conflict/operation code runs in the browser *by construction*, not via a hand-written port.

```bash
mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore package   # BUILD SUCCESS, ~10s
```

Output: `target/vellum-engine-mergecore-*/…/sources/com/humanfactor/emf/repository/**/*.impl.java.js` — including
`merge/Merger`, `conflict/OppositeReservations` (its Java-17 `record Claim` transpiled **directly**, no down-levelling),
`conflict/FineGrainedConflictStrategy`, `conflict/ReservationConflictDetector`, `transport/WireCodec`,
`model/ModelElementId`, and the exported `MergeCoreBundle` entrypoint. **82 real `repository-core` source files → JS.**

## How it stays honest (no fork of the core)

J2CL transpiles whole modules, and `repository-core` mixes the client merge code with server code (JDBC, `java.net.http`,
crypto, SLF4J) that J2CL can't emulate — and the KIE `build` goal has no source-exclude knob. So this module does **not**
depend on `repository-core` as a transpiled module. Instead it **copies exactly the browser-safe closure** into a
generated source root (`target/browser-src`, a build artifact) and transpiles that self-contained set:

- **Copied (the closure):** `merge` / `conflict` / `operation` / `model` / `change` / `version`, plus the top-level
  `transport` (`WireCodec`, `Json`, …) and `api` value/exception types, plus `protocol/CommitToken`. Verified
  self-contained: the only cross-package reference out of this set is `protocol.CommitToken`, pulled in explicitly.
- **Not copied:** `server`-adjacent packages (`config`, `security`, `crypto`, `logging`, `tracing`, `protocol` bar
  `CommitToken`, `resilience`, `integrity`, `event`, `api/admin|backup|quota`, `transport/http`), and the merge **audit
  cluster** (`MergeAuditExport` & co.) — the merge core's only `MessageDigest` user, referenced by nothing outside
  itself.

The real sources in `repository-core` remain the single source of truth; nothing is forked or moved.

## The bounded port, itemised

Adopting the KIE `org.kie.j2cl.tools:j2cl-maven-plugin` `0.23.8` (transpiler `v20260527-1`) cleared the Java-17 language
wall for free (exit (a)). What remained was the ordinary JRE-emulation gap, and it was genuinely small — a probe
confirmed the modern KIE JRE **emulates `java.time.Instant` and `java.util.UUID`** (the two feared unknowns), leaving only:

| Gap (not emulated) | Fix (in `repository-core`, behaviour-preserving) | Sites |
| --- | --- | --- |
| `Stream.toList()` (Java 16) | `.collect(Collectors.toList())`, kept immutable via `Collections.unmodifiableList` where returned | `Merger`, `ConflictResult`, `CreateDeleteOperation` |
| `String.format("\\u%04x", …)` | manual 4-digit hex via `Integer.toHexString` | `Json` |
| `MessageDigest` | n/a — confined to the excluded audit cluster | (scoped out) |

These four edits are in-place in the shared core (they compile and behave identically for the desktop/server build),
so there is **no parallel source set and no sync tax** — the exit-(a) payoff over exit (b).

## Scope achieved, and what's next

This bundles the **merge/conflict/operation/model/wire** core — the parity-critical heart. It does **not** yet include
the sync/`WorkspaceSdk` surface (`ProjectSpace`, `SynchronizationController`, the `repository-client`/`clientkit`
layers), which pulls in more packages and its own emulation gaps. Extending the copied closure to that surface, wiring
`VellumEngine`'s seam bridges (`vellum-engine-web`) onto the bundle, and running the merge-algebra **parity gate** (2.8)
against the transpiled `Merger` are the remaining phase-2 steps — now unblocked, since the toolchain and the core both
transpile.

`target/` is git-ignored; re-run the command above to regenerate.
