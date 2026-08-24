# vellum-engine-web — the browser engine (J2CL transpile)

**ADR 0015 phase 2.** This module transpiles the Java client tier to JavaScript with **J2CL**, so a browser runs the
*exact*, server-validated merge and sync-protocol code the desktop and CLI clients run — **parity by construction**,
the reason Option C was chosen over a hand-written TypeScript port. The transpiled engine is hosted in a Web Worker and
wired to the browser seam implementations shipped in [`vellum-client-web`](../vellum-client-web).

> **Status: scaffold.** This module is **not** in the default reactor and does **not** build in a plain `mvn` run. It is
> opt-in via the root `web-engine` profile and requires the J2CL toolchain, which this environment does not have
> (J2CL is Bazel-native; the Maven route below downloads the Closure compiler + JRE emulation on first use). The pom's
> plugin version and the JsInterop annotations are first-build placeholders. What *is* real and verified today is
> everything the transpile depends on: the `Path`-free seams (phases 2.1/2.2) and the browser seam implementations
> (2.3/2.4/2.5) in `vellum-client-web`.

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

In a network-capable environment with the J2CL toolchain available:

```bash
mvn -Pweb-engine -pl vellum-engine-web -am package
```

The first run downloads the Closure compiler and the J2CL JRE emulation. Output is a Closure-optimized JS bundle for the
`com.humanfactor.emf.repository.web.VellumEngine` entrypoint, imported by the Worker.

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
