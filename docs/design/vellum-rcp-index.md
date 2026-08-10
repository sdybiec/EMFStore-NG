# Vellum Workbench — Specification Index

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
| **M3 · M8** | [vellum-rcp-local-server-and-acl.md](vellum-rcp-local-server-and-acl.md) | Local Vellum spawn/health/stop; **project-scoped ACL** (list/grant/revoke, last-admin invariant) | ACL API + transport (M8) |
| **M4** | [vellum-rcp-share-checkout.md](vellum-rcp-share-checkout.md) | Model Repositories view, Share, Checkout / Checkout Branch, Delete on server | `listProjects` + `deleteProject` |
| **M5** | [vellum-rcp-commit-update-dialogs.md](vellum-rcp-commit-update-dialogs.md) | commit/update operations tree, composite/overall counts, update preview | `previewUpdate` |
| **M6** | [vellum-rcp-merge-wizard.md](vellum-rcp-merge-wizard.md) | `MergeSession` over `ConflictSurface`/`Merger`, per-conflict choose-side, Keep-All | none |
| **M7** | [vellum-rcp-history-browser.md](vellum-rcp-history-browser.md) | version graph, branches/tags lanes, HEAD/BASE markers, compare/diff | `VersionSummary` topology + tags |
| **M9** | [vellum-rcp-file-attachments.md](vellum-rcp-file-attachments.md) | `File` node + `NodeKind.FILE`, content-addressed blobs, lazy download, choose-side merge | `File` node + GC reachability |
| **M10** | [vellum-rcp-developer-perspective.md](vellum-rcp-developer-perspective.md) | change-package inspector, sync trace, read-only server status, `traceId` correlation | none (read-only surfaces) |
| **M11** | [vellum-rcp-packaging-and-tests.md](vellum-rcp-packaging-and-tests.md) | Tycho on `repository-rcp`, p2-wrap, cross-platform product, four-tier test matrix, product SBOM | none |

> M8 shares a document with M3; its ACL extension row is folded into the M3 · M8 entry above.

## Server / wire extensions (implemented)

The sample app is mostly RCP over the existing SDK. These small **additive** server/wire changes are the only
back-end work it requires. All are now implemented in `repository-server` / `repository-client` with round-trip
integration tests, except the two pieces noted as deferred.

| Extension | Milestone | Status | Implemented at | Verified by |
|---|---|---|---|---|
| Project-scoped ACL — list/grant/revoke, last-admin invariant | M8 | ✅ done | `SecuredRepositoryService.{listGrants,grantRole,revokeRole}` + `LastAdminException`; `RepositoryHttpClient.{listGrants,grantRole,revokeRole}` | `ProjectAclOverHttpTest` |
| `listProjects` / `deleteProject` | M4 | ✅ done | `SecuredRepositoryService` + `PersistenceProvider.deleteProject`; `RepositoryHttpClient.{listProjects,deleteProject}` | `ProjectAdminOverHttpTest` |
| `previewUpdate` (dry-run incoming change package) | M5 | ✅ done | `SynchronizationController.previewUpdate` → `client.UpdatePreview` | `SynchronizationControllerPreviewTest` |
| `VersionSummary` topology (`previous`, `mergedFrom`) | M7 | ✅ done | `VersionSummary` + server/client `history` | `HistoryTopologyOverHttpTest` |
| Version-event SSE stream (`GET /projects/{id}/events`) for push auto-update | realtime | ✅ done | `RepositoryHttpServer.withNotifications` + `streamVersionEvents`; `RepositoryHttpClient.subscribeVersionEvents` | `AutoUpdateOverSseTest` |
| `VersionSummary` tags | M7 | ⏳ deferred | needs a tag store (no data source on `Version` yet) | — |
| `File` node + `NodeKind.FILE`; blob reachability | M9 | ✅ done | `DirectoryFacade.{createFile,setBlobHash}`, `NodeKind.FILE`, `model.FileNodes.reachableBlobHashes` | `FileNodesTest`, `DirectoryFacadeFileTest` |
| Blob GC pass consuming the reachability set | M9 | ⏳ deferred | `BlobStore.gc(reachable)` has no caller to wire into yet | — |

Everything else — perspectives, views, dialogs, wizards, diagnostics, packaging — is client/RCP-only.

## Production gateway bindings (wired)

The workbench view-model seams (in `repository-rcp/com.vellum.workbench.core`) bind to the real server through
these production implementations, so the RCP view-models drive the extensions above end-to-end. All live in
`com.vellum.workbench.core`, which depends only on `repository-client` — never `repository-server` (ADR 0001).

| Binding | Milestone | Seam → backed by | Verified by |
|---|---|---|---|
| `HttpRepositoryGateway` | M4 | `RepositoryGateway` → `RepositoryHttpClient` | `WorkbenchGatewaysOverHttpTest` |
| `HttpHistoryGateway` | M7 | `HistoryGateway` → `RepositoryHttpClient` (`VersionSummary`→`HistoryEntry`) | `WorkbenchGatewaysOverHttpTest` |
| `HttpAclGateway` | M8 | `AclGateway` → `RepositoryHttpClient` | `WorkbenchGatewaysOverHttpTest` |
| `ControllerSyncGateway` | M5 | `SyncGateway` → `ProjectSpace` + `SynchronizationController` | `WorkbenchGatewaysOverHttpTest` |
| in-process `LocalServerLauncher` | M3 | `LocalServerLauncher`/`ServerHandle` → `ServerLauncher.Node` | `LocalServerControllerOverLauncherTest` |
| `SseCommitNotifier` | realtime | `RemoteCommitNotifier` → `RepositoryHttpClient.subscribeVersionEvents` (SSE) → `AutoUpdater` | `AutoUpdateOverSseTest` |

## Implementation status

- **Workbench core (SWT-free view-models)** — `repository-rcp/com.vellum.workbench.core`: M1 workspace model,
  M3 local-server controller, M4 repositories, M5 commit/update, M6 merge, M7 history, M8 permissions,
  M10 diagnostics — plus the four gateway bindings above. **72 headless unit tests.**
- **Server & wire extensions** — implemented in `repository-server` / `repository-client`, each with an HTTP
  round-trip integration test; two pieces deferred (tags, the blob-GC pass).
- **Gateway bindings** — wired and verified end-to-end against a live `RepositoryHttpServer`.
- **Not yet built** (needs the Eclipse UI runtime / target platform): the M0/M1 Tycho product + SWT shell and
  views (structurally scaffolded, unbuilt here), M2 EMF onboarding, the M9 blob-service + navigator UI, and the
  M11 SWTBot / end-to-end tiers.

## Related ADRs

- [ADR 0001 — repository module split](../adr/0001-repository-module-split.md) (reproducible builds; server dist
  ships as a launch resource, not OSGi-wired — M0/M11).
- [ADR 0002 — model-level access control](../adr/0002-model-level-access-control.md) (background for the M8 ACL
  extension).
- [ADR 0003 — local credential store](../adr/0003-local-credential-store.md) (the local auth provider the bundled
  Local Vellum can use — M3).
