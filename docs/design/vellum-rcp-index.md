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

## Server / wire extensions (consolidated)

The sample app is mostly RCP over the existing SDK. These small **additive** server/wire changes are the only
back-end work it requires — each flagged in its drill-down:

| Extension | Milestone | Nature |
|---|---|---|
| Project-scoped ACL (list/grant/revoke roles, last-admin invariant) | M8 | new API + transport, project-role gated |
| `listProjects` / `deleteProject` | M4 | new API + transport, project-role gated |
| `previewUpdate` (dry-run incoming change package) | M5 | new read API + transport |
| `VersionSummary` topology fields + tags | M7 | additive fields on an existing read |
| `File` node + `NodeKind.FILE`; GC reachability pins blobs | M9 | reserved-structure metamodel + retention |

Everything else — perspectives, views, dialogs, wizards, diagnostics, packaging — is client/RCP-only.

## Related ADRs

- [ADR 0001 — repository module split](../adr/0001-repository-module-split.md) (reproducible builds; server dist
  ships as a launch resource, not OSGi-wired — M0/M11).
- [ADR 0002 — model-level access control](../adr/0002-model-level-access-control.md) (background for the M8 ACL
  extension).
- [ADR 0003 — local credential store](../adr/0003-local-credential-store.md) (the local auth provider the bundled
  Local Vellum can use — M3).
