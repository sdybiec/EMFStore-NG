# vellum-engine-web — the browser engine (J2CL transpile)

**ADR 0015 phase 2.** This module transpiles the Java client tier to JavaScript with **J2CL**, so a browser runs the
*exact*, server-validated merge and sync-protocol code the desktop and CLI clients run — **parity by construction**,
the reason Option C was chosen over a hand-written TypeScript port. The transpiled engine is hosted in a Web Worker and
wired to the browser seam implementations shipped in [`vellum-client-web`](../vellum-client-web).

> **Status: superseded by [`vellum-engine-mergecore`](../vellum-engine-mergecore), and it does not build.** This
> module is **not** in the default reactor, is named by no CI workflow, and is kept as the record of ADR 0015 phase 2
> rather than as something that runs. The engine the browser actually ships is `vellum-engine-mergecore`, which
> transpiles a hand-picked source closure instead of depending on the reactor's jars, and which the five parity
> harnesses and the Tier-WA torture harness exercise on every push.
>
> **Where it stops today**, measured from a cold cache on 2026-09-10 with
> `mvn -Pweb-engine -pl vellum-engine-web -am package`: **8 errors in 2 files, and none of them are ours.** The
> transpile fails inside `com.google.elemental2:elemental2-core:1.2.1` — `AsyncGenerator.java` and
> `AsyncIterator.java` cannot see `elemental2.promise` — and stops there, so **no Vellum source is ever evaluated**.
> Bumping elemental2 to `1.3.2` does not help (13 errors in 3 files, same cause). There is no KIE fork of elemental2
> on Maven Central to match the KIE plugin against.
>
> **This corrects a stale claim.** The paragraph here used to say the transpile "stops only on the normal
> JRE-emulation cost (29 errors / 11 files — mostly classes that should be excluded, plus ~5 one-line emulation
> gaps)". That was true when it was written and describes a state the build no longer reaches: the failure has moved
> from *our* JRE-emulation gaps to a *third-party* artifact that will not transpile at all. The number was left
> uncorrected because nothing ran this profile — it is in no workflow, and `mvn verify` does not build it. The
> earlier finding it records is still worth reading: the `-source 8` language wall on the Vertispan `0.22.0` plugin
> was real, and adopting **KIE `org.kie.j2cl.tools:j2cl-maven-plugin` 0.23.8** (transpiler `v20260527-1`) cleared it
> with no source change — that is why `vellum-engine-mergecore` uses that plugin and works.
>
> What is real and verified today is everything the transpile depends on: the `Path`-free seams (phases 2.1/2.2) and
> the browser seam implementations (2.3/2.4/2.5) in `vellum-client-web`.

## What gets transpiled

`repository-core` + the browser-relevant subset of `repository-client` / `repository-clientkit` +
`repository-clientkit-jsonld` — the operation model, change packages, merge/reconciliation, conflict policy, the
`ProjectSpace`/`SynchronizationController` sync loop, and the `WorkspaceSdk` façade.

**Excluded** (reimplemented over browser primitives, not transpiled): `server/*` (local-server launch, N/A remotely),
`net/*` (truststore/connectivity, native to the browser), and `realtime/*` (daemon-thread pollers, replaced by native
`EventSource`/`WebSocket`). J2CL fails fast on any `java.nio.file` / `java.net.http` reference it is asked to compile —
which is exactly the check that the seam refactors (2.1 the `WorkspaceStore` key, 2.2 the `PendingLog`) removed those
types from the transpiled surface.

## Build

In a network-capable environment (the toolchain artifacts come from Maven Central on first use):

```bash
mvn -Pweb-engine -pl vellum-engine-web -am package
```

The first run downloads the Closure compiler and the J2CL JRE emulation. Output is a `BUNDLE_JAR` (switch to `ADVANCED`
for the smallest production bundle) JS bundle for the `com.humanfactor.emf.repository.web.VellumEngine` entrypoint,
imported by the Worker.

## First transpile — findings

> **TL;DR — resolved.** The first run (Vertispan `0.22.0`) hit a `-source 8` language wall; adopting the KIE
> `org.kie.j2cl.tools` `0.23.8` plugin **clears it with no source change** (Java 17 accepted). See the exit-(a)
> resolution at the end of this section. The rest of this section records the original diagnosis that led there.

Running the command above in this proxied build got past every environmental question and reached a single, precise
toolchain limit:

- **The Maven J2CL route works here.** `com.vertispan.j2cl:j2cl-maven-plugin:0.22.0` and the J2CL JRE-emulation
  (`jre-v20230718`) + Closure bundles resolve and download through the agent proxy from Maven Central. J2CL is *not*
  Bazel-only — the Vertispan Maven plugin is a real, self-contained route, and it ran.
- **The reactor deps build.** `repository-core`, `-client`, `-clientkit`, and `-clientkit-jsonld` compiled and packaged
  as the transpile's inputs; the plugin then entered its `bytecode`/transpile step.
- **The wall: the frontend is fixed at `-source 8`.** The transpile aborts with **32 errors**, all one class of problem —
  J2CL 0.22.0 parses the Java sources at `-source 8` and rejects the Java 17 language features `repository-core` uses:
  **records** (24), **pattern-matching `instanceof`** (5), **switch expressions / rules** (2), and **private interface
  methods** (1). The plugin's `build` goal exposes `compilationLevel`, `languageOut` (the Closure *output* JS level), and
  `enableSourcemaps` — but **no input Java source-level knob**, so this cannot be raised by configuration.

  ```
  [ERROR] .../api/BlobRef.java:4  records are not supported in -source 8
  [ERROR] .../config/Config.java:202  switch expressions are not supported in -source 8
  [ERROR] .../conflict/FineGrainedConflictStrategy.java:89  pattern matching in instanceof is not supported in -source 8
  [ERROR] Failed to execute goal com.vertispan.j2cl:j2cl-maven-plugin:0.22.0:build (build-js) on project vellum-engine-web
  ```

Two ways forward were identified — **(a)** a J2CL toolchain whose frontend accepts Java 17, or **(b)** a Java-8 source
set for the transpiled subset ([prototyped and priced](../vellum-engine-proto/README.md): feasible, but with a standing
parallel-source sync tax). **Exit (a) was then investigated and won — it is real, on Central, and needs zero source
changes.** This pom now uses it (`${j2cl.maven.plugin.group}` = `org.kie.j2cl.tools`).

### Exit (a) — resolved: the KIE `j2cl.tools` plugin transpiles Java 17

The Vertispan `com.vertispan.j2cl` line tops out at `0.22.0` (transpiler `v20230718-1`, `-source 8`), but it is **not**
the only Maven J2CL route. The actively-maintained continuation is **`org.kie.j2cl.tools:j2cl-maven-plugin`** (the KIE /
Drools team), at **`0.23.8`** with transpiler **`v20260527-1`** (≈3 years newer) — both on Maven Central, both reachable
through the proxy here. Two builds confirmed it:

- **A Java-17 probe** with all four blocking idioms in one class (a `record`, pattern-matching `instanceof`, a switch
  expression, and a `default`+`private` interface method) **transpiles green** through KIE `0.23.8` — records and all.
- **The real core**, re-run with the KIE plugin (`mvn -Pweb-engine -pl vellum-engine-web -am package`), produces
  **zero** `-source 8` language errors — every record, pattern match, and switch expression in `repository-core` is
  accepted with **no source change**.

The build then stops at a **different, smaller, and expected** wall — the normal J2CL *JRE-emulation* cost: **29 errors
across 11 files**, all `cannot find symbol` / `package org.slf4j does not exist`, in two clean buckets:

1. **Classes that were always meant to be excluded** (host/server concerns, same category as `server/*`/`net/*`/
   `realtime/*`): SLF4J logging (`LogLevelController`, `CorrelationContext`), PBKDF2 / post-quantum crypto
   (`Pbkdf2PasswordHasher`, `PostQuantumSignatureScheme`, `SecretsProvider`), and `System.getenv` host config
   (`ConfigSource`). These go away by turning on `excludedPaths` (below) — they don't belong in the browser engine.
2. **A tiny set of real JRE-emulation gaps in the genuine transpiled surface** — essentially two idioms: `Stream.toList()`
   (Java 16; `Merger`, `CreateDeleteOperation`, `ConflictResult` — replace with `collect(Collectors.toList())`) and one
   `String.format("\\u%04x", …)` in `Json` (replace with a manual hex helper). A handful of one-line changes.

**Net: the language wall is gone for free (exit a), and phase 2.6's remaining work is the ordinary, bounded J2CL port** —
scope the transpile with `excludedPaths` and close ~5 emulation gaps — not the shared-core regression exit (b) implied.
The parity gate (2.8) and the Worker runtime (2.7) are ready to receive the engine once that bounded port produces a bundle.

## The seam bridges (`com.humanfactor.emf.repository.web`)

The transpiled engine reaches the browser through three JsInterop seams, mirroring the three `vellum-client-web` stores:

| Engine seam (Java) | Browser store (`vellum-client-web`) | Sync? | Bridge |
| --- | --- | --- | --- |
| `PendingLog` | `OpfsPendingLogStore` (OPFS sync handle) | **synchronous** | `BridgedPendingLog` — direct |
| `WorkspaceStore` | `IndexedDbWorkspaceStore` | asynchronous | worker orchestration (see below) |
| `RepositoryEndpoint` | `RepositoryEndpoint` (fetch) | asynchronous | worker orchestration (see below) |

### Sync/async bridging — the central design point

The engine's Java seams are **synchronous**, and J2CL cannot block on a JS `Promise`. This splits the three seams:

- **Pending log — direct.** OPFS synchronous access handles honor a synchronous durable-before-return contract inside a
  Worker, so `BridgedPendingLog` adapts `JsPendingLogStore` straight to the Java `PendingLog` seam: it serializes each
  operation with `WireCodec` (the same framing the desktop `FilePendingLog` uses) and calls the byte store. This is the
  concrete template for a seam bridge.

- **Workspace store & endpoint — hoisted, not adapted.** IndexedDB and `fetch` are async-only, so they are *not* wrapped
  in a synchronous Java adapter (that adapter cannot exist). Instead the Worker orchestration layer keeps the async I/O
  *outside* the synchronous engine:
  - **Workspace store:** pre-load the registry (and any snapshot a checkout needs) into memory `await`-ing IndexedDB
    *before* invoking the synchronous engine; flush writes back `await`-ing *after*. The engine sees an in-memory view.
  - **Endpoint:** a sync/merge round is `await fetch`-driven from the Worker — fetch the changes, run the *synchronous*
    merge against them, then `await` the commit. The network never blocks the synchronous merge.

  This is why the engine runs in a **Web Worker**, and why **Web Locks** enforce one writer per workspace across tabs.

## Exit criterion (unchanged)

Completing `VellumEngine` (the `WorkspaceSdk` verbs over the bridged/cached seams) is gated by the **conformance TCK
translated to a JS runner, plus a merge-algebra fixture suite proving byte-for-byte agreement with the Java client** —
the property that makes transpilation worth its cost. Until that gate is green, the browser engine is not trusted for
offline merge.
