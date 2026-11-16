# ADR 0004 — Extract the offline client-kit (`repository-clientkit`)

- **Status:** Implemented
- **Date:** 2026-08-10
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0001](0001-repository-module-split.md) (the core/client/server split this builds on),
  [vellum-rcp-index.md](../design/vellum-rcp-index.md) (the view-models and gateway bindings being promoted),
  [vellum-rcp-application.md](../design/vellum-rcp-application.md) (the RCP app that now consumes the kit)

---

## Context

The Vellum Workbench was built "verifiable-first": every workbench feature landed as an **SWT-free view-model over
an injectable seam** in `repository-rcp/com.vellum.workbench.core`, headless-unit-tested with fakes, with a
production binding over `repository-client` and an end-to-end test against a real `RepositoryHttpServer`. That
module accumulated the whole client-side application layer — workspace model (M1), local-server control (M3),
repositories (M4), commit/update (M5), merge incl. choose-side file conflicts (M6/M9), history (M7), permissions
(M8), diagnostics (M10), editor selection (M2), realtime auto-update, and file attachments (M9) — **103 headless
unit tests**, plus its HTTP gateway/transport bindings.

The platform now needs to support **other offline clients that are not RCP/SWT** — a JavaFX or Compose desktop app,
a CLI, a headless daemon. Three facts frame the decision:

1. **The layer is already presentation-agnostic.** An audit found **zero** UI-toolkit imports (no `org.eclipse.*`,
   no Swing, no JavaFX) and **no** third-party dependency beyond `repository-client` and the JDK. Every view-model
   sits over a seam (`SyncGateway`, `RepositoryGateway`, `RemoteCommitNotifier`, `FileNodeStore`, `BlobTransport`,
   `DecisionRenderer`, …); the RCP-specific pieces (advisors, SWT views, editors) live in the separate
   `com.vellum.workbench.*` bundles, not here.

2. **Its name and location lied about its scope.** It sat under the `repository-rcp` Tycho aggregator and was named
   `com.vellum.workbench.core` — "workbench" reads as RCP. Any non-RCP client would be importing something that
   looks like part of the Eclipse app.

3. **The RCP bundles never actually resolved it.** They `Require-Bundle: com.vellum.workbench.core`, but the module
   was a plain Maven `jar` (not an `eclipse-plugin`) and was **not** in the target platform — so PDE could not bind
   it. The dependency was aspirational.

## Decision

Promote the SWT-free application layer to a **top-level, presentation-agnostic module**:

- New module **`repository-clientkit`** (`com.humanfactor.emf:repository-clientkit`, `jar`), a sibling of
  `repository-core`/`-client`/`-server`/`-emf`, depending on **`repository-client` only**.
- Rename the namespace **`com.vellum.workbench.core.*` → `com.humanfactor.emf.repository.clientkit.*`**, so it joins
  the SDK family and sheds the RCP "workbench" identity. Sub-packages are unchanged (`repo`, `sync`, `merge`,
  `history`, `acl`, `diag`, `editor`, `realtime`, `files`, `server`).
- The RCP `com.vellum.workbench.*` bundles become **consumers** of the kit: their `Require-Bundle` now names the
  kit's wrapped bundle `com.humanfactor.emf.repository-clientkit`, which the target-platform Maven location provides
  (ADR-0001-style p2-wrapping) — so, as a side effect, the RCP bundles resolve the layer for the first time.
- `repository-integration-tests` depends on `repository-clientkit` (test scope) and exercises its production
  bindings over a real server, unchanged but renamed.

### Layering (unchanged invariant, wider reach)

```
repository-core ─▶ repository-client ─▶ repository-clientkit ─▶ {RCP app, JavaFX app, CLI, daemon, …}
                                    └────────────────────────▶ repository-integration-tests (test)
```

The kit never depends on `repository-server` (ADR 0001); that invariant is now a **feature** — a thin client
reuses the whole application layer without dragging a server/Jetty stack in.

## Consequences

**What every offline JVM client reuses vs provides.** Reuses: all view-models, all seams, and the HTTP
gateway/transport bindings. Provides: its presentation, a thread marshaller (an `UpdateGuard` implementation for its
own event loop — the RCP one marshals onto the SWT display thread), OS integration (file pickers hand `BlobService`
bytes it already accepts), credential storage, and app lifecycle.

**The threading contract is now explicit.** The view-models are single-threaded-by-convention; callers marshal
mutations onto their own loop. This was implicit under RCP (the `UpdateGuard` seam); as a shared layer it is a
documented contract, and each client ships its own marshaller (synchronous for a CLI, `Platform.runLater` for
JavaFX, the display thread for RCP).

**Non-JVM clients.** The kit is JVM. For web/TS or native clients the **wire protocol** (HTTP/SSE endpoints,
change-package/operation encoding, client-side SHA-256 blob addressing) is the real cross-language contract, and
this kit is its reference implementation — its tests double as conformance vectors. Options range from
reimplementing the thin view-models per language to running the kit as a local host process behind IPC (the shape
the `editsession` host/session split already uses).

**Deferred, intentionally.** (1) A full JPMS `module-info` / stable `Automatic-Module-Name` is deferred to stay
consistent with the rest of the reactor, which uses no module descriptors yet. The artifact's automatic module name
is `repository.clientkit`, but only because the JDK derives it from the jar's file name: no `Automatic-Module-Name`
header pins it, so a renamed jar gets a different name. This line used to call that name "stable"; ADR 0011 now
carries the deferred item with that measurement behind it. (2) Splitting the kit into `…-model` / `…-http` / `…-testkit` (a TCK from the
existing fakes) is deferred until a second real consumer justifies it — one module today. (3) `editor` (EMF-editor
selection) is the one presentation-adjacent package; it is SWT-free (opaque editor-id strings) so it ships in the
kit, but generalizing it further is left for when a non-EMF client needs it.

**Migration cost.** Mechanical: a package rename across the moved files and their consumers (the four RCP bundles
and five integration tests). Verified green — the kit's 103 unit tests and the 11 clientkit-consuming integration
tests pass under the new coordinates.
