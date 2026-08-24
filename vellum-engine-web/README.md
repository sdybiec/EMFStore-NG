# vellum-engine-web — the browser engine (J2CL transpile)

**ADR 0015 phase 2.** This module transpiles the Java client tier to JavaScript with **J2CL**, so a browser runs the
*exact*, server-validated merge and sync-protocol code the desktop and CLI clients run — **parity by construction**,
the reason Option C was chosen over a hand-written TypeScript port. The transpiled engine is hosted in a Web Worker and
wired to the browser seam implementations shipped in [`vellum-client-web`](../vellum-client-web).

> **Status: first transpile attempted — blocked on the toolchain's Java source level, not on availability.** This
> module is **not** in the default reactor and does **not** build in a plain `mvn` run; it is opt-in via the root
> `web-engine` profile. The first real `mvn -Pweb-engine` run (see [First transpile — findings](#first-transpile--findings))
> proved the Maven J2CL route **is** reachable and runnable in a proxied build — it downloaded the Closure compiler + JRE
> emulation, built the four reactor deps, and entered the transpile — then failed at one well-defined wall: the
> `j2cl-maven-plugin` **0.22.0** frontend parses Java at `-source 8` and cannot consume the Java 17 language level
> `repository-core` is written in. What *is* real and verified today is everything the transpile depends on: the
> `Path`-free seams (phases 2.1/2.2) and the browser seam implementations (2.3/2.4/2.5) in `vellum-client-web`.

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

**Two ways forward, both real work (neither a config tweak):**

1. **A J2CL toolchain whose Java frontend accepts source 17.** `0.22.0` is the newest `com.vertispan.j2cl:j2cl-maven-plugin`
   on Central, so this means moving off the Maven-plugin route to a newer J2CL (its Bazel distribution, or a locally-built
   plugin) that has caught up to Java 17 — a toolchain-provisioning task, not a code change here.
2. **Down-level the transpiled subset to Java 8.** Rewrite `repository-core` (+ the transpiled client subset) to avoid
   records, pattern matching, switch expressions, and private interface methods. This is a large, undesirable regression
   of the *shared* core the desktop/server/CLI also compile, so it is only viable if the transpiled classes are split
   into a J2CL-friendly source set — itself a significant refactor.

The parity gate (2.8) and the Worker runtime (2.7) are ready to receive the engine the moment one of these produces a
JS bundle; nothing downstream is blocked by anything other than this frontend limit.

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
