# Vellum Workbench — Specification Index

**Status:** live index — a **scope map, not a build-state record**. The tables below say what each milestone
*covers* and which server/wire extension it needed, never whether it shipped. For build state read the
individual drill-down's Status line (all eleven were corrected in the audit sweep; see the
[audit ledger](design-note-audit-ledger.md)). Every `vellum-rcp-*.md` note in this directory is listed here,
checked both ways.

Map of the Eclipse RCP sample-application spec: the master document plus one drill-down per milestone. Start with
the master spec for the whole picture; open a drill-down for the design detail, pseudo-code, and diagrams of a
single milestone.

- **Master spec:** [vellum-rcp-application.md](vellum-rcp-application.md) — purpose, personas, bundle/feature
  structure, workbench UI, domain model, workflows, the server ACL extension (§8), and the M0–M11 plan.

---

## Milestone map

```mermaid
flowchart TD
  M0["M0 · Scaffolding"] --> M1["M1 · Workbench shell"]
  M1 --> M2["M2 · EMF onboarding"]
  M1 --> M3["M3 · Local server + login"]
  M3 --> M4["M4 · Share / checkout"]
  M4 --> M5["M5 · Commit / update"]
  M5 --> M6["M6 · Merge Wizard"]
  M5 --> M7["M7 · History Browser"]
  M4 --> M8["M8 · Access control"]
  M4 --> M9["M9 · File / blob attach"]
  M3 --> M10["M10 · Developer perspective"]
  M2 --> M11["M11 · Packaging + tests"]
  M6 --> M11
  M7 --> M11
  M8 --> M11
  M9 --> M11
  M10 --> M11
```

**Critical path:** M0 → M1 → M3 → M4 → M5 → M6 → M11. M2 (onboarding) and M10 (developer) parallelize after their
prerequisites; M8 (ACL) carries the one server-side change and can proceed in parallel once M4 exists.

## Drill-downs by milestone

| Milestone | Drill-down | Focus | Server / wire extension it flags |
|---|---|---|---|
| **M0 · M1** | [vellum-rcp-scaffolding-and-shell.md](vellum-rcp-scaffolding-and-shell.md) | bundle skeletons, `.target`, product/branding; advisors, Modeling perspective, workspace model over the SDK, Model Explorer, extension seams | none |
| **M2** | [vellum-rcp-emf-onboarding.md](vellum-rcp-emf-onboarding.md) | metamodel registry, reflective editing, change recorder install, `StructuredEmfRepository` | none |
| **M3 · M8** | [vellum-rcp-local-server-and-acl.md](vellum-rcp-local-server-and-acl.md) | Local Vellum spawn/health/stop (+ orphan detection & reaping via pidfile, §A.10 — spec); **project-scoped ACL** (list/grant/revoke, last-admin invariant) | ACL API + transport (M8) |
| **M4** | [vellum-rcp-share-checkout.md](vellum-rcp-share-checkout.md) | Model Repositories view, Share, Checkout / Checkout Branch, Delete on server | `listProjects` + `deleteProject` |
| **M5** | [vellum-rcp-commit-update-dialogs.md](vellum-rcp-commit-update-dialogs.md) | commit/update operations tree, composite/overall counts, update preview | `previewUpdate` |
| **M6** | [vellum-rcp-merge-wizard.md](vellum-rcp-merge-wizard.md) | `MergeSession` over `ConflictSurface`/`Merger`, per-conflict choose-side, Keep-All | none |
| **M7** | [vellum-rcp-history-browser.md](vellum-rcp-history-browser.md) | version graph, branches/tags lanes, HEAD/BASE markers, compare/diff | `VersionSummary` topology + tags |
| **M9** | [vellum-rcp-file-attachments.md](vellum-rcp-file-attachments.md) | `File` node + `NodeKind.FILE`, content-addressed blobs, lazy download, choose-side merge | `File` node + GC reachability |
| **M10** | [vellum-rcp-developer-perspective.md](vellum-rcp-developer-perspective.md) | change-package inspector, sync trace, read-only server status, `traceId` correlation | none (read-only surfaces) |
| **M11** | [vellum-rcp-packaging-and-tests.md](vellum-rcp-packaging-and-tests.md) | Tycho on `repository-rcp`, p2-wrap, cross-platform product, four-tier test matrix, product SBOM | none |

> M8 shares a document with M3; its ACL extension row is folded into the M3 · M8 entry above.

**Notes:** [vellum-rcp-startup-font-prewarm.md](vellum-rcp-startup-font-prewarm.md) — the SVG-icon startup freeze
(JSVG font enumeration on the UI thread) and the AWT font pre-warm that fixes it, with the verification matrix.
[vellum-rcp-history-browser-tree.md](vellum-rcp-history-browser-tree.md) — options & considerations for turning the
M7 History Browser's flat table into a **tree** (change-package expansion + an owner-drawn version-graph column).
[vellum-rcp-model-repositories-vs-emfstore.md](vellum-rcp-model-repositories-vs-emfstore.md) — feature-by-feature
comparison of the M4 **Model Repositories** view against EMFStore's **EMFStore Browser** (`RepositoryView`), plus a
prioritized roadmap for the gaps. **Roadmap #1–#6 prototyped** (§9.1–§9.6): multi-server roots, per-node
connect + session-aware handlers, saved-servers registry, Permissions from the project row, project history
export/import, and certificate management (a managed truststore that gates TLS trust) — each SWTBot- or
integration-verified. History export is also now **self-contained** — B(iii) (§9.7) bundles the project's `.ecore`
metamodel so it re-imports on a workbench that lacks it, assembled client-side around the metamodel-agnostic server.
The Export/Import History handlers delegate their bundling/registration to a single `HistoryPortability` collaborator,
wired end-to-end (real gateway → HTTP → secured server + the live workbench metamodel registry) by
`HistoryHandlersEndToEndLiveTest`, and their commands take optional `path`/`projectId` parameters so they are
scriptable through the command service (`HistoryCommandServiceLiveTest`). A **Quick Export History** menu item reuses
that seam — the same `exportHistory` command with an `@default` path parameter — to one-click export to
`~/vellum-exports/<project>.vellumhistory` with no Save dialog. The server can also **serve a project's metamodel** on
demand (B(i), §9.8) — stored as opaque bytes: `ShareActions.shareLocal` publishes the project's `.ecore` at share and
`Checkouts.checkout` fetches-and-registers it on checkout when the workbench lacks it (through a `MetamodelDistribution`
seam the EMF layer binds — the same inversion the change-tree icons use), so a project on a metamodel this workbench
never had opens after checkout (`MetamodelDistributionLiveTest`, `MetamodelDistributionLiveViewTest`). Those two flows
now **prefer the server-wide, content-addressed catalog** (B(ii), §9.9) — publishing to it at share, fetching from it on
checkout, so identical metamodels are stored once across projects — and fall back to the per-project attachment when the
server has no catalog. `RepositoryService.collectCatalogGarbage` reclaims catalog blobs no project references (an
operator maintenance op, keeping a blob a live metamodel still shares by content address). Only full dynamic-EPackage
registration (the rest of #7, likely won't-do) remains.

**Runbooks:** [../multi-user-demo.md](../multi-user-demo.md) — demonstrating two clients against one shared server:
divergent edits → rejected commit → Merge Wizard, plus live auto-update over SSE (one shared server, isolated
workspaces, and the traps).

## Server / wire extensions (implemented)

The sample app is mostly RCP over the existing SDK. These small **additive** server/wire changes are the only
back-end work it requires. All are now implemented in `repository-server` / `repository-client` with round-trip
integration tests.

| Extension | Milestone | Status | Implemented at | Verified by |
|---|---|---|---|---|
| Project-scoped ACL — list/grant/revoke, last-admin invariant | M8 | ✅ done | `SecuredRepositoryService.{listGrants,grantRole,revokeRole}` + `LastAdminException`; `RepositoryHttpClient.{listGrants,grantRole,revokeRole}` | `ProjectAclOverHttpTest` |
| `listProjects` / `deleteProject` | M4 | ✅ done | `SecuredRepositoryService` + `PersistenceProvider.deleteProject`; `RepositoryHttpClient.{listProjects,deleteProject}` | `ProjectAdminOverHttpTest` |
| `previewUpdate` (dry-run incoming change package) | M5 | ✅ done | `SynchronizationController.previewUpdate` → `client.UpdatePreview` | `SynchronizationControllerPreviewTest` |
| `VersionSummary` topology (`previous`, `mergedFrom`) | M7 | ✅ done | `VersionSummary` + server/client `history` | `HistoryTopologyOverHttpTest` |
| `AbstractOperation.involvedModelElements()` (element-scoped history primitive) | M7 | ✅ done | `AbstractOperation` default (primary + recursive sub-ops) with `Single`/`MultiReferenceOperation` overrides for referenced ends; `serialVersionUID` pinned to keep the persisted format | `InvolvedModelElementsTest`, `BinaryVersionCodecTest` (golden blob) |
| Version-event SSE stream (`GET /projects/{id}/events`) for push auto-update | realtime | ✅ done | `RepositoryHttpServer.withNotifications` + `streamVersionEvents`; `RepositoryHttpClient.subscribeVersionEvents` | `AutoUpdateOverSseTest` |
| `VersionSummary` tags | M7 | ✅ done | `server.tag.TagStore`/`InMemoryTagStore` + `RepositoryService.{tag,removeTag,tags}` (version-exists guard, tag move) surfaced on `SecuredRepositoryService`, the `/projects/{id}/tags` endpoints, and `VersionSummary.tags`/`HistoryEntry.tags` | `VersionTagServiceTest`, `VersionTagsOverHttpTest` |
| `File` node + `NodeKind.FILE`; blob reachability | M9 | ✅ done | `DirectoryFacade.{createFile,setBlobHash}`, `NodeKind.FILE`, `model.FileNodes.reachableBlobHashes` | `FileNodesTest`, `DirectoryFacadeFileTest` |
| Blob GC pass consuming the reachability set | M9 | ✅ done | `blob.BlobGarbageCollector` over the `blob.ReachableBlobs` seam; `server.RepositoryReachableBlobs` walks all projects/branches/versions and unions `FileNodes.reachableBlobHashes` into the keep-set | `BlobGarbageCollectorTest` (incl. history-only retention) |
| `AuditEvent.traceId` (exact trace↔audit correlation) | M10 | ✅ done | `AuditEvent` gains `traceId`; `AdminControlApi`/`AdminService.record` stamp `TraceContext.current()` at record time; threaded through the wire (`AdminHttpServer`↔`AdminHttpClient`), the JDBC trail (`audit_log.trace_id` + additive migration), and the WORM hash chain | `AuditTraceIdOverHttpTest`, `AuditEventTest` |

Everything else — perspectives, views, dialogs, wizards, diagnostics, packaging — is client/RCP-only.

## Production gateway bindings (wired)

The workbench view-model seams (in `repository-clientkit`) bind to the real server through
these production implementations, so the RCP view-models drive the extensions above end-to-end. All live in
`com.humanfactor.emf.repository.clientkit`, which depends only on `repository-client` — never `repository-server` (ADR 0001).

| Binding | Milestone | Seam → backed by | Verified by |
|---|---|---|---|
| `HttpRepositoryGateway` | M4 | `RepositoryGateway` → `RepositoryHttpClient` | `WorkbenchGatewaysOverHttpTest` |
| `HttpHistoryGateway` | M7 | `HistoryGateway` → `RepositoryHttpClient` (`VersionSummary`→`HistoryEntry`) | `WorkbenchGatewaysOverHttpTest` |
| `HttpAclGateway` | M8 | `AclGateway` → `RepositoryHttpClient` | `WorkbenchGatewaysOverHttpTest` |
| `ControllerSyncGateway` | M5 · M6 | `SyncGateway` → `ProjectSpace` + `SynchronizationController` (commit/update, plus `conflicts()`→`ConflictInbox` and `resolveWith(prompt)`→interactive merge) | `WorkbenchGatewaysOverHttpTest`, `WorkbenchMergeOverHttpTest` |
| in-process `LocalServerLauncher` | M3 | `LocalServerLauncher`/`ServerHandle` → `ServerLauncher.Node` | `LocalServerControllerOverLauncherTest` |
| `SseCommitNotifier` | realtime | `RemoteCommitNotifier` → `RepositoryHttpClient.subscribeVersionEvents` (SSE) → `AutoUpdater` | `AutoUpdateOverSseTest` |

## Real-time auto-update (push, no polling)

A checked-out project can refresh itself the moment someone else commits, instead of relying only on a manual
**Update**. The `AutoUpdater` (`com.humanfactor.emf.repository.clientkit.realtime`) watches a project through a
`RemoteCommitNotifier` seam; on each remote `VersionEvent` it runs the same `SyncGateway.update()` as M5 through an
`UpdateGuard`, then reports the outcome (`UPDATED` refreshes editors/History; `CONFLICT` hands off to the Merge
Wizard — never a silent merge). The seam has two production bindings, one per deployment shape:

- **Co-located server** — `NotificationTransportCommitNotifier` subscribes directly to the in-process SDK
  `NotificationTransport` version-event bus the server publishes to. No network hop.
- **Remote HTTP server** — `SseCommitNotifier` subscribes to a **Server-Sent Events** stream over the same HTTP
  transport as every other call, so a remote workbench gets push notifications without polling.

### Version-event SSE endpoint

`GET /projects/{id}/events` — a long-lived `text/event-stream` (spec §14.5), READ-gated (authorized via `headOf`
before the stream is held open, so authz failures return cleanly rather than mid-stream).

- **Frames.** One `data:` frame per commit carrying `{ projectId, branch, version }` as JSON; a `: ping` comment
  frame every 20 s while idle keeps the connection and any intermediaries warm.
- **Server fan-out.** `RepositoryHttpServer.withNotifications(bus)` attaches the same `NotificationTransport` the
  service publishes to. The server subscribes **once per project** and fans each event into a per-connection queue;
  the write to each queue is a non-blocking `offer`, so one slow client can never stall the publisher or the other
  subscribers. Needs a worker pool (`withWorkerThreads`) so a held-open stream never starves other requests.
- **Client.** `RepositoryHttpClient.subscribeVersionEvents(projectId, onCommit)` opens the stream, blocks until
  the server's handshake line arrives (so no commit is missed between subscribe and the first read), then a daemon
  reader thread parses frames; it returns an `AutoCloseable` that closes the stream and stops the thread.

The auto-update logic is identical across both bindings — only the source of the `VersionEvent`s differs — and
`com.humanfactor.emf.repository.clientkit` still depends only on `repository-client`, never `repository-server` (ADR 0001).

### Workbench wiring

`AutoUpdateService` (`com.vellum.workbench.ui`) is the running workbench's owner of this machinery: the
`WorkbenchAdvisor` starts it at `postStartup` and stops it at `preShutdown`. It follows the published
`RepositorySession` and the `WorkspaceView`, keeping **one `AutoUpdater` per non-`LOCAL` (checked-out/shared)
project** — each over a `SseCommitNotifier` on the connected client and a per-project `ControllerSyncGateway` — and
tears watchers down on disconnect or when a project goes away. The update runs on the UI thread (an `UpdateGuard`
marshals it there, serializing it with editing), and the reaction is marshaled onto the display thread: an applied
update refreshes the History Browser and Model Explorer; a `CONFLICT` opens the same `MergeWizard` the manual Update
uses (with choose-side file rendering) — never a silent merge. It also **re-materializes open editors**: any editor
implementing the ui-bundle `WorkspaceViewEditor` seam is asked to reload — the reflective editor rebuilds its EMF
resource from the (now-advanced, shared) `ProjectSpace`, so a passive viewer follows remote commits live. An editor
with **uncommitted local edits is left untouched** (the incoming changes are already in the space and surface on the
next manual commit/update), so a working copy is never disturbed. The kit realtime seams stay headless-tested
(`AutoUpdateOverSseTest`); the service is the thin SWT lifecycle glue over them.
Verified end-to-end by `AutoUpdateOverSseTest`: client A commits over HTTP and client B auto-updates over its SSE
stream, with a second case asserting the frame carries the right `projectId`/`branch`/`version`.

## Implementation status

- **Offline client-kit (SWT-free view-models, `repository-clientkit`)** — `repository-clientkit`: M1 workspace model,
  M3 local-server controller, M4 repositories, M5 commit/update, M6 merge, M7 history, M8 permissions,
  M9 file attachments (`BlobService` — client-side hashing, local cache, commit-time upload with dedup; plus
  choose-side file-conflict rendering for the M6 Merge Wizard),
  M10 diagnostics — plus the four gateway bindings above and the realtime auto-update seams. **103 headless
  unit tests.**
- **Non-RCP reference consumer** — `repository-clientkit-cli` (`VellumCli`): a headless command-line client that
  drives the kit's view-models against a remote HTTP server with no embedded server, supplying only text
  presentation. It exercises repositories + checkout (M4), commit/update (M5), interactive choose-side merge (M6:
  `update`→`merge`→`keep-mine`/`keep-theirs`→`resolve`), file attachments + replace (M9), history with tag lanes and
  version tagging (M7: `tag`/`tags`/`untag`), permissions with the last-admin guard (M8), realtime auto-update
  over SSE (`watch`/`updates`), and the M10 diagnostics through the kit — change-package inspection
  (`inspect [--canonize] [--raw]` over `ChangePackageInspector`), a session sync trace (`commit`/`update` timed and
  recorded through `DiagnosticsRecorder`, dumped by `trace` with the propagated `traceId` and version range), and a
  bug-report bundle (`bundle <path>` writing README + sync-trace NDJSON as a zip via `DiagnosticBundle`).
  It is the working proof of
  ADR 0004 — a second consumer reusing every view-model/seam/binding — verified by a full-session test, a
  two-client auto-update-over-SSE scenario, and a two-client file-conflict-and-resolve scenario against a live server.
- **Conformance TCK** — `repository-clientkit-testkit` (ADR 0004): reusable in-memory fakes plus JUnit contract
  base classes for five seams — `BlobTransportContract`, `FileNodeStoreContract` (M9), `AclGatewayContract` (M8),
  `RepositoryGatewayContract` (M4), `HistoryGatewayContract` (M7, pinning the `previous`/`headOf` topology and that
  a tag surfaces only on the version it points at) — each run against the fake **and** the production binding over a
  live server, so the seams' implementations provably agree. It immediately caught a real bug: `ProjectSpaceFileNodeStore.replace`
  queued the size change for commit but never applied it locally, so a pre-commit `list()` showed the stale size
  (now fixed).
- **Server & wire extensions** — implemented in `repository-server` / `repository-client`, each with an HTTP
  round-trip integration test. The last two deferrals are now closed: the blob-GC pass has its caller
  (`BlobGarbageCollector` over `RepositoryReachableBlobs`), and version tags have a `TagStore` surfaced through the
  service, the `/projects/{id}/tags` endpoints, and `VersionSummary.tags`/`HistoryEntry.tags`.
- **Gateway bindings** — wired and verified end-to-end against a live `RepositoryHttpServer`.
- **M2 EMF onboarding, over the kit** — proven headless by `EmfOnboardingOverKitTest`: an EMF model is projected
  into a versioned `Project` (`EmfModelMapper`), shared, checked out and materialized back to EMF, edited via the
  plain EMF API (auto-recorded by `NotificationChangeRecorder`), committed through the kit's `ControllerSyncGateway`,
  and pulled by a second client who sees the edit in its EMF model — the Workbench's core purpose (versioning EMF
  models) against the kit's sync, with no reflective-editor UI.
- **Opt-in client-kit EMF layer (`repository-clientkit-emf`, ADR 0005)** — the client-side EMF code that M2 uses
  (`EmfModelMapper`, `ResourcePerModelMapper`, the `EmfMaps`/`EmfEnums`/`EmfFeatureMaps`/`EmfTypes`/`EmfElementIds`/
  `EmfProject` helpers, and the `NotificationChangeRecorder`/`CommandStackChangeRecorder`/`TransactionalChangeRecorder`
  recorders) is extracted out of `repository-emf` into its own module under `com.humanfactor.emf.repository.clientkit.emf`,
  depending only on `repository-clientkit` + Ecore — never on `repository-server`. The server-side EMF façade
  (`StructuredEmfRepository`) stays in `repository-emf`. EMF is a `compile` dependency of the new module (opt-in
  *layer*: the base kit stays EMF-free), so a non-RCP client versions EMF models by adding one dependency with no
  server/Jetty on its classpath. The no-server edge is enforced by a `ModuleBoundaryTest` rule, and a round-trip
  conformance TCK (`EmfMappingContract`: ids, scalar/int/enum attributes, multi-valued containment) runs both
  in-process and over a live server so the mapper and the wire path can never drift. **50 unit tests move with the
  layer; the two-way TCK and the full reactor stay green.**
- **RCP UI tier (`repository-rcp`, authored under `-Ptycho`)** — SWT/JFace parts binding the kit's view-models,
  compiled only against the Eclipse target platform (not in this headless reactor). Beyond the M0/M1 shell (advisors,
  Modeling perspective, Model Explorer), the two perspective-declared auxiliary views are now written: the **Model
  Repositories view** (M4) over `ModelRepositoriesModel` (project id / head / checked-out) and the **History Browser
  view** (M7) over `HistoryModel` (version graph with HEAD/BASE markers and tag lanes, and a **Compare** action —
  `CompareVersionsHandler` + `CompareDialog` on its context menu — that renders the attribute-level change log for one
  selected version, vs its parent, or two, the range ordered older→newer, over `HistoryModel.compareSingle`/
  `compareRange` and the shared `OperationRenderer`; **the ordering is kit-tested**, and an **element-scope filter** —
  the Model Explorer's *Show Element History* (`ShowElementHistoryHandler`) narrows the browser to the versions that
  touched the selected node's element via `HistoryModel.rowsInvolving`, over the new SDK primitive
  `AbstractOperation.involvedModelElements()` (**kit- and SDK-tested**); *Show All Versions* clears it, and
  **Open Version (Read-Only)** (`OpenVersionHandler`, emf bundle) materializes the selected version via
  `checkoutVersion` into the reflective editor's read-only mode — no change recorder, opened beside the live editor),
  both observing a published
  `RepositorySession` seam on `WorkbenchSession` and the Model-Explorer selection. A **Connect action** (`ConnectDialog`
  + `ConnectHandler`, on the Vellum menu) logs a `RepositoryHttpClient` in through `RepositoryConnector`, builds the
  M4/M7 gateways, and publishes the `RepositorySession` — lighting up both views; `DisconnectHandler` clears it. A
  **Start/Stop Local Vellum action** (M3: `StartLocalServerHandler`/`StopLocalServerHandler` over the kit's
  `LocalServerController`) spawns the bundled server as a **child JVM** (the kit's `ChildProcessLauncher`, bound by the thin
  `ChildProcessServerLauncher` adapter — ADR 0001, no
  OSGi link to `repository-server`), polls `/readyz` to ready, and auto-connects as `admin/admin` — so a first-run
  user gets a working server with no terminal or Connect dialog; `preShutdown` stops the child. (The child-launch
  contract — env-driven port + `admin:admin` + `/readyz`=200 — is verified against the real `ServerLauncher`.)
  **Checkout / Checkout Branch** (M4: `CheckoutHandler`/`CheckoutBranchHandler` on the Model Repositories context menu
  and the Vellum menu) fetch the selected server project (`client.checkout`/`branches`) and materialize it into the
  workspace through the kit's **`WorkspaceView.checkout`** — a durable, checked-out `ProjectSpaceView` that the Model
  Explorer shows and that survives a restart (the recipe the SDK's own `WorkspaceSdk.checkout` uses; **unit-tested
  here**, `WorkspaceViewCheckoutTest`). This is the path that populates the workspace so the commit/update/attach/edit
  flows have something to act on. **Share** (M4: `ShareHandler` + `ShareDialog` on the Model Explorer context menu)
  promotes a `LOCAL` project to the connected server — `client.share` mints v0 and makes the sharer ADMIN — then
  transitions the node to `SHARED` via the kit's **`WorkspaceView.share`** (same durable-register recipe as checkout;
  **unit-tested here**). Its source is the **Import Model** action (M2 onboarding; `ImportModelHandler` in the emf
  bundle): it resolves an EMF `.xmi`'s metamodel through the M2 registry, maps it to a `Project` with the same
  `EmfModelMapper` the reflective editor uses, and adds it to the workspace as a durable LOCAL project via
  **`WorkspaceView.createLocal`** (**unit-tested here**, including the local→share transition; enabled by a
  `FilesystemWorkspaceStore` fix that round-trips a null-origin/LOCAL handle).
  **Delete on server** (M4: `DeleteProjectHandler` on the Model Repositories context menu only — destructive, so
  kept off the Vellum top menu) permanently removes the selected server project (versions/branches/ACL) via the
  kit's `RepositoryGateway.deleteProject` (ADMINISTER-gated, the `deleteProject` server extension). It demands a
  **typed confirmation** equal to the project id before firing, then re-publishes the `RepositorySession` so the
  Model Repositories view re-lists and drops the project — completing M4.
  **Commit/Update dialogs** (M5): a **Commit dialog** (`CommitDialog` + `CommitHandler`) previews the pending change
  set over `CommitViewModel` (each operation labelled by the shared `OperationRenderer`), collects the log message
  (with previous-message reuse), uploads pending attachment blobs, then commits — reporting the new version or telling
  the user to update on a rejected commit. An **Update dialog** (`UpdateDialog` + `UpdateHandler`) previews the
  incoming span over `UpdateViewModel` (base→head, version count, operations) and, on confirm, applies it; a
  `CONFLICT` opens the **Merge Wizard** (M6: `MergeWizard` + `MergeWizardPage` over `MergeSession`, with per-row and
  bulk keep-mine/keep-theirs, soft warnings, choose-side file rendering, and `resolveWith(prompt)` on finish). A **Permissions view** (M8: `PermissionsView` + `GrantDialog`)
  shows the selected project's role grants over `PermissionsModel` and grants/changes/revokes through it — the
  last-admin invariant is enforced by the view-model (`canRevoke`/`canChangeTo`), which refuses a change that would
  leave a project adminless rather than send it. **Model-Explorer attachment actions** (M9: `AttachHandler` /
  `OpenAttachmentHandler` / `ReplaceAttachmentHandler` / `RemoveAttachmentHandler`, on the navigator's context menu)
  attach a picked file to the selected folder, open a File node's bytes in the OS app, replace or remove it — all
  over a per-project `BlobService` (`ProjectSpaceFileNodeStore` + `HttpBlobTransport`), with a selected File node
  mapped back to its `Attachment` by element id. A **Reflective model editor** (M2, `com.vellum.workbench.emf`:
  `ReflectiveModelEditor` + `OpenModelHandler`) materializes a checked-out project's versioned `Project` back into an
  EMF `XMIResource` (`EmfModelMapper`, ADR-0005 layer) against its metamodel, edits it reflectively through EMF.Edit's
  `ReflectiveItemProviderAdapterFactory` (tree + Properties view, no generated code), and installs a
  `NotificationChangeRecorder` so every EMF edit becomes a recorded operation on the `ProjectSpace` — feeding the same
  pending change set the M5 Commit dialog sends. The same editor also serves a **read-only historical mode** (M7 §9):
  when its input carries a `version`, it materializes the `checkoutVersion` snapshot with no editing domain and no
  recorder — a viewer over history that opens beside the live editor. A version opens there when a live open of the
  model would not use a generated editor; otherwise that generated editor shows it, read-only (§9). A live editor also implements the
  `WorkspaceViewEditor` seam so the realtime `AutoUpdateService` can **re-materialize it** after a remote commit
  advances its (shared) `ProjectSpace`; an editor with uncommitted local edits is left untouched. The metamodel is
  resolved through a `MetamodelResolver` seam backed
  by the **metamodel registry**: dynamic `.ecore` metamodels are loaded via a **Register Metamodel** action
  (`RegisterMetamodelHandler`) and resolve by nsURI, with generated metamodels resolving through the global
  `EPackage.Registry` fallback. Presentation only — every decision stays in the kit's headless-tested view-models.
- **Metamodel registry** (`repository-clientkit-emf`, headless-tested) — `MetamodelRegistry`: `load(.ecore)` via the
  mapper's own `loadMetamodel`, `register(EPackage)`, and `resolve(nsUri)` (loaded metamodels first, then EMF's global
  registry). Four unit tests (dynamic-`.ecore` load, programmatic register, global fallback, unknown→empty); the RCP
  `RegistryMetamodelResolver` and Register-Metamodel action bind to it.
- **Developer perspective (M10, `com.vellum.workbench.dev`; builds under `-Ptycho`)** — the diagnostics tier for
  persona #2, a **Developer** perspective (`DeveloperPerspectiveFactory`) that keeps the Model Explorer + editors and
  swaps the auxiliary area for three read-only views over the kit's headless-tested M10 view-models. The
  **Change-Package Inspector** (`ChangePackageInspectorView` over `ChangePackageInspector`) shows the selected
  project's pending change set at two levels — semantic (the shared `OperationRenderer`) and raw wire (the exact
  `WireCodec.encodeChangePackage` JSON) — with a **Canonize** toggle that reveals what commit/update actually applies,
  refreshing live on `ProjectSpace.onChange`. The **Sync Trace** (`SyncTraceView` over a session-scoped
  `DiagnosticsRecorder`) is a live ring-buffer timeline of every commit/update — timing, `traceId`, and outcome — with
  NDJSON **Export**; it installs the recorder on `WorkbenchSession` only for its lifetime, so `CommitHandler`/
  `UpdateHandler` record through `WorkbenchSession.traced(...)` only while the Developer perspective observes and the
  Modeling perspective pays nothing. The **Server Status** view (`ServerStatusView`) scrapes the unauthenticated
  `/metrics` on a timer and, after an operator signs in (`OperatorSignInDialog`; the bundled Local Vellum accepts
  `admin/admin`), shows node readiness / configured quotas / recent audit through the `AdminHttpClient` read methods —
  degrading to metrics-only with a hint otherwise. The one enabling SDK change is a `RepositoryHttpClient.baseUri()`
  read accessor (compiled + unit-tested here) so the status view can derive the `/metrics` and admin endpoints on the
  same server. The **export bundle** (§7) — Sync Trace NDJSON + a best-effort `/metrics` snapshot collected into one
  zip for a bug report — is the kit's `DiagnosticBundle` (headless, reproducible, **unit-tested here**) behind an
  "Export Bundle…" action on the Sync Trace view. **Trace correlation** (§5) links the views by a captured version
  range: a commit/update records its `fromVersion`→`toVersion` on the trace row (`DiagnosticsRecorder.aroundVersioned`
  via `WorkbenchSession.tracedVersioned`), so selecting that row drives the Inspector to a VERSION source — the exact
  change package it sent, fetched over `getChanges(from,to)` — and marks the Server Status audit rows for the same
  request. That audit match is **exact**: the `AuditEvent` schema now carries a `traceId` the server stamps from the
  request's `traceparent` at record time (through the wire, the JDBC trail, and the WORM hash chain), so
  `TraceCorrelation.matchesAudit` keys on it (falling back to the resulting-version heuristic only for trace-less
  background-job events). The `TraceCorrelation` logic, the `AuditEvent` schema, and the propagation are
  **tested here** (`TraceCorrelationTest`, `AuditEventTest`, `AuditTraceIdOverHttpTest`).
- **Product packaging (M0/M1, defined; builds under `-Ptycho`)** — the `.product`
  (`com.vellum.workbench.app/vellum-workbench.product`: `type="features"`, the workbench feature + the `org.eclipse.rcp`
  / `emf.ecore` / `emf.edit.ui` root features, launcher, JavaSE-17 VM, instance-area default) and the
  `com.vellum.workbench.feature` now list the **current** bundle set: the workbench bundles (`ui`/`emf`/`dev`/`app`)
  plus the bnd-wrapped client-tier SDK — `repository-core`/`-client`/`-clientkit`/`-clientkit-emf` under their
  hyphenated `${mvnGroupId}.${mvnArtifactId}` symbolic names, and `org.slf4j` — with the deleted
  `com.vellum.workbench.core` and the server-side `repository-emf` correctly dropped. Branding (product name/appName,
  about text, window title, perspective) is wired in the app bundle. The feature also **bundles the Local Vellum
  server dist** (M3): `maven-dependency-plugin` assembles the minimal runtime (`repository-server` + `repository-core`
  + `slf4j-api`) into `target/dist/server`, declared a **product root file** (`root.folder.server`) so the p2
  director installs it to `<install>/server/` for the kit's `ChildProcessLauncher` — no OSGi link to the server
  (ADR 0001). Verified end-to-end: the assembled dist boots with the child's env to `/readyz`=200.
- **Tycho materialization + SWTBot (M11, authored; runs under `-Ptycho`)** — the `tycho` profile is wired to the
  Tycho lifecycle: `tycho-maven-plugin` (the build extension enabling the OSGi packagings),
  `target-platform-configuration` (against `com.vellum.workbench.target`, four OS/ws/arch environments, JavaSE-17),
  a `com.vellum.workbench.product` `eclipse-repository` module whose `tycho-p2-director` materializes and archives
  the runnable product per platform, and a `com.vellum.workbench.tests` `eclipse-test-plugin` running an **SWTBot UI
  suite** under `tycho-surefire`'s UI harness. Over a shared `WorkbenchBotTest` bot, the suite drives the launched
  product: the shell smoke test (views + Vellum menu, M0/M1), the Vellum/EMF menu structure (M4/M5/M2), the
  disconnected-guard dialogs (Commit/Update → "connect first", M5), the Connect dialog open/cancel (M4), the Model
  Repositories and History Browser context menus (Checkout/Delete, Compare/Open-Version — M4/M7), and the Developer
  perspective's diagnostics views (M10). Built with
  `xvfb-run mvn -Ptycho -pl repository-rcp -amd clean verify` on a machine with the target platform + a display; this
  headless reactor can't resolve the Eclipse p2 repos or launch a UI, so it is authored, not run here.
- **Not yet built** — the Workbench is complete across M0–M11; the only remaining test work is the **end-to-end
  tier** (an SWTBot case driving a spawned Local Vellum through the full connect→checkout→commit→auto-update loop),
  which sits alongside the landed SWTBot UI suite. The Tycho/UI tiers run on a developer/CI machine with the target
  platform; everything else is built and tested here.

## Related ADRs

- [ADR 0001 — repository module split](../adr/0001-repository-module-split.md) (reproducible builds; server dist
  ships as a launch resource, not OSGi-wired — M0/M11).
- [ADR 0002 — model-level access control](../adr/0002-model-level-access-control.md) (background for the M8 ACL
  extension).
- [ADR 0003 — local credential store](../adr/0003-local-credential-store.md) (the local auth provider the bundled
  Local Vellum can use — M3).
- [ADR 0004 — offline client-kit](../adr/0004-offline-client-kit.md) (the SWT-free view-model layer extracted to
  `repository-clientkit` for non-RCP clients).
- [ADR 0005 — client-kit EMF layer](../adr/0005-client-kit-emf-layer.md) (the opt-in EMF mapping/recorders extracted
  to `repository-clientkit-emf` for non-RCP EMF clients — M2).
