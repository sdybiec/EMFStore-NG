# ADR 0011 — A headless, offline, metamodel-agnostic Vellum SDK

- **Status:** Accepted — all four implementation phases built: the finished `WorkspaceSdk` façade, the de-static
  session with its services lifted onto injectable seams, the formalized `MetamodelBinding` bundle, and the phase-4
  cleanups ([vellum-sdk.md](../design/vellum-sdk.md) tracks each). One item is deferred: JPMS module names. No spine
  jar declares an `Automatic-Module-Name` yet, so a module-path consumer gets names derived from the jar's filename.
- **Date:** 2026-08-18
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0004](0004-offline-client-kit.md) (the SWT-free, EMF-free `repository-clientkit`),
  [ADR 0005](0005-client-kit-emf-layer.md) (the opt-in client-kit EMF layer),
  [ADR 0006](0006-offline-first-client-architecture.md) (the offline-first runtime this SDK exposes),
  [ADR 0008](0008-framework-neutral-model-mapper-seam.md) (the `ModelMapper` seam the metamodel fast path builds on),
  [ADR 0009](0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md) (JSON-LD/JSON bindings; the CRDT
  boundary the SDK does not cross),
  [ADR 0020](0020-an-rcp-integration-kit.md) (**amends this record's "the workbench retains all of its UI"** —
  that sentence serves a headless integrator and leaves an RCP one with a one-class UI surface, so the reusable
  RCP layer beneath the application is proposed for the SDK feature; its step 3 overlaps this record's phase 2
  on `RepositoryConnector` / `RepositorySession`, and which record owns them is open);
  companion design note [vellum-sdk.md](../design/vellum-sdk.md) (the detailed map, API sketch, and refactor backlog).

---

## Context

Vellum ships one first-class consumer — the Eclipse RCP **Vellum Workbench** — plus a thin non-UI reference client,
the CLI. Third-party developers want to embed Vellum in their own applications: a **headless** (no SWT, no Eclipse),
**offline-capable**, well-documented client API to connect, share, checkout, edit, commit, update, detect and resolve
conflicts, and react to live events, from plain Java.

The pieces already exist. ADR 0004/0005 peeled a metamodel-agnostic, SWT-free client out of the workbench, and the
subsequent tiers form a clean spine:

- [`repository-core`](../../repository-core) — the metamodel-agnostic algebra: `Project`/`ModelElement`/
  `ModelElementId`, the operation taxonomy, `ChangePackage`, `Merger`/`ConflictDetector`/`HeadlessMergePolicy`,
  `RepositoryEndpoint` (the neutral transport contract), `Tls`, `SessionId`.
- [`repository-client`](../../repository-client) — a headless, EMF-free client: `RepositoryHttpClient`, `ProjectSpace`
  (a durable offline working copy — pending-op log + base snapshot + replay recovery), `SynchronizationController`
  (commit/update/sync with a shared conflict gate + merge), `ApiChangeRecorder` (neutral change recording),
  `ConflictSurface`, `WorkspaceSdk`/`Workspace`/`FilesystemWorkspaceStore`, SSE version-events + WebSocket presence.
- [`repository-clientkit`](../../repository-clientkit) — SWT-free seams and view-models (`SyncGateway`, `AclGateway`,
  `HistoryGateway`, `BlobTransport`, `RemoteCommitNotifier`, `PresenceTransport`, `ConnectivityMonitor`, `SyncEngine`
  outbox, `AutoUpdater`, and the `ModelMapper` seam under `clientkit/mapping/`).
- [`repository-clientkit-testkit`](../../repository-clientkit-testkit) — a conformance TCK: every seam has an
  in-memory fake *and* a production HTTP binding pinned to identical behaviour.

Two facts make this a *packaging* decision rather than a build: **`repository-client` is already the headless SDK
spine** (a non-UI caller drives the full flow through `RepositoryHttpClient` + `ProjectSpace` +
`SynchronizationController`), and **`repository-clientkit-cli` already proves the extraction** — a second, non-RCP,
non-EMF consumer sitting purely on the neutral substrate. What is missing is a single documented façade, a handful of
finished methods, the reusable logic still trapped in the RCP bundles, and a named per-metamodel fast path.

## Decision

**Ship the Vellum SDK by promoting and packaging the existing client tiers — not by building anew.** Specifically:

1. **`repository-client` is the public SDK spine**, exposed behind a completed high-level façade (`WorkspaceSdk` /
   `VellumClient`): `open(root)` → `addServer` → `login` → `share`/`checkout` → `use` → `edit`/`commit`/`update`/
   `resolve`. Its later-phase methods are today `UnsupportedOperationException` stubs; **finishing them is the
   productization work.** The neutral seams (`RepositoryEndpoint`, the gateways, `ProjectSpace`,
   `SynchronizationController`, `ChangeRecorder`) remain exposed as the low-level tier for embedding and tests.

2. **Offline-first and the single-writer threading contract are first-class in the API**, not incidental: the durable
   pending log, base-snapshot recovery, the `SyncEngine` outbox, `ProjectSyncStatus`, and an **injectable serializing
   executor** seam so realtime/auto-update hop edits onto the integrator's own loop instead of assuming SWT.

3. **The RCP workbench becomes a *consumer* of the SDK, not its home.** Reusable client logic currently coupled to the
   UI is refactored down into the SDK: de-static the `WorkbenchSession` god-singleton into an injectable context, and
   lift the four `com.vellum.workbench.ui.services.*` managers (auto-update, sync-engine, conflict-policy, presence)
   behind injectable executor/store/logger seams. The workbench keeps its views, dialogs, and handlers.

4. **Per-metamodel "fast paths" are opt-in `MetamodelBinding` bundles over the existing `ModelMapper<M>` SPI**
   (ADR 0008). A binding packages four collaborators — structural projection (`ModelMapper`), change capture
   (`ChangeRecorder`, at a live-recorder or snapshot-diff fidelity), metamodel-derived conflict policy, and a
   metamodel-distribution provider — self-registered with a `ModelMapperResolver`. EMF (`repository-clientkit-emf`)
   and JSON-LD (`repository-clientkit-jsonld`) become the two reference bindings; the neutral substrate stays the
   universal, binding-free fallback.

The conformance TCK guards every seam through the refactor. The wire protocol and the client tiers are unchanged.

## Options considered

### A. Status quo — no SDK; integrators copy the CLI or reach into `clientkit` directly
Rejected. The surface is undocumented and unstable, the offline/realtime/conflict logic trapped in the RCP bundles is
unreachable, and every integrator re-derives the multi-step wiring. It also invites drift between what integrators use
and what the workbench uses.

### B. Build a new SDK from scratch over the HTTP API
Rejected. It discards the offline engine, the durable change recorder, the conflict-detection/merge core, and the
conformance TCK — the bulk of the client investment — and would immediately drift from the workbench's behaviour, since
the two would no longer share code.

### C. Promote & package the existing tiers — **chosen**
`repository-client` as the spine behind a finished `WorkspaceSdk`; extract the UI-trapped logic; formalize the metamodel
bindings. Maximum reuse, one behaviour shared by the SDK and the workbench, and the TCK already pins the seams. The cost
is finishing stubs, a mechanical-but-wide de-static of `WorkbenchSession` (~61 dependents), and two naming cleanups.

### D. Elevate `repository-clientkit` (the view-model seams) as the SDK surface
Rejected as the *primary* surface, adopted as the *SPI* tier. The clientkit view-models are oriented at the RCP (merge
sessions, catalog models, presence-UI marshalling) and assume a host loop; exposing them as the headline API would leak
that shape. Instead `repository-client` is the spine and the clientkit gateways/notifiers/transports are the pluggable
SPI beneath it.

## Consequences

**Positive**
- One documented, headless, offline-first surface; the workbench and third-party apps share the same client code and
  the same behaviour (guaranteed by the TCK).
- Offline-first becomes a first-class, demonstrable selling point rather than an internal detail.
- Metamodel support is opt-in and pluggable: a developer adds one dependency (`vellum-sdk-emf` / `vellum-sdk-jsonld`)
  or stays on the neutral substrate; EMF is not privileged anywhere in the core.
- The refactor is mostly *de-static → inject → relocate* (much of the logic is already SWT-free), not a rewrite.

**Costs / risks**
- `WorkspaceSdk`'s stubbed phases must be finished (the productization gap).
- De-static-ing `WorkbenchSession` touches ~61 files; it must land before the four services can be lifted.
- The single-writer threading contract must be documented and backed by an injectable serializing executor, or
  integrators will corrupt `ProjectSpace` state from multiple threads.
- Two dualities to reconcile for a coherent public surface: two `ServerConnection` types (`client.workspace` vs
  `clientkit.repo`) and two `BlobRef` records (transport vs bundle-export).
- The public artifact/module boundary and JPMS module names are an open decision (one `vellum-sdk` aggregate vs. the
  current fine-grained modules).

**Neutral**
- The RCP workbench retains all of its UI (views, dialogs, wizards, preferences, the reflective editor); only reusable
  non-UI logic moves.
- The SDK ships the existing `CredentialStore` implementations (in-memory / encrypted-file / keychain); the Equinox
  secure-storage binding stays an RCP implementation of that SPI.
- CRDT stays out of the mapper layer (ADR 0009): the SDK's merge story remains operation-based, with live-edit CRDT a
  possible future intra-version layer composing at the commit seam.

## Implementation phases

Each phase lands behind the conformance TCK; the detail lives in [vellum-sdk.md](../design/vellum-sdk.md).

1. **Finish `WorkspaceSdk`** — implement the stubbed phases (`logout`, `forget`, `edit`, `resolve`,
   `checkoutVersion`, `importBundle`, `removeServer`), document the threading contract, and ship the end-to-end
   example gallery as tests.
2. **De-static the session and lift the services** — `WorkbenchSession` → injectable context; move the four
   `services/*` managers behind injectable executor/store/logger seams; relocate the already-SWT-free operation
   primitives (`ShareActions`, the non-UI half of `Checkouts`, `HistoryPortability`, `RepositoryConnector`,
   `RepositorySession`).
3. **Formalize the `MetamodelBinding` bundle** over the `ModelMapper` SPI, retrofitting the EMF and JSON-LD bindings as
   the two reference implementations.
4. **Cleanups** — reconcile the dual `ServerConnection`/`BlobRef`, promote the IoC seams (`MetamodelDistribution`,
   `MetamodelResolver`), and settle the public module/JPMS boundary.

## References

- Companion design note: [vellum-sdk.md](../design/vellum-sdk.md).
- Spine: [`repository-client`](../../repository-client), [`repository-core`](../../repository-core),
  [`repository-clientkit`](../../repository-clientkit), [`repository-clientkit-testkit`](../../repository-clientkit-testkit).
- Reference consumers: [`repository-clientkit-cli`](../../repository-clientkit-cli) (headless, neutral),
  `repository-rcp/com.vellum.workbench.*` (the RCP workbench).
- Metamodel bindings: [`repository-clientkit-emf`](../../repository-clientkit-emf),
  [`repository-clientkit-jsonld`](../../repository-clientkit-jsonld), and the `clientkit/mapping/` seam in the kit.
