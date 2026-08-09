# Vellum Workbench (`repository-rcp`)

The Eclipse RCP sample application for Vellum. Full design:
[`docs/design/vellum-rcp-index.md`](../docs/design/vellum-rcp-index.md) and the per-milestone drill-downs.

This module deliberately keeps **two build worlds apart** (per the M11 packaging design), so the repository
root's `mvn verify` stays green with no Eclipse target platform:

| World | What | Built by |
|---|---|---|
| **Plain Maven** | `com.vellum.workbench.core` — the SWT-free `WorkspaceModel` over the SDK, fully unit-tested | the default reactor (`mvn verify` at the repo root) |
| **Tycho / OSGi** | the bundles (`app`, `ui`, `emf`, `dev`), `feature`, `product`, and `target` | the `tycho` profile only — needs a resolvable target platform |

## Layout

```
repository-rcp/
  com.vellum.workbench.core/     built + tested by default   (WorkspaceModel, ProjectNode, events)
  com.vellum.workbench.target/   .target — pinned Eclipse + EMF + SWTBot        (tycho profile)
  com.vellum.workbench.emf/      reflective editor glue (M2 scaffolding)        (tycho profile)
  com.vellum.workbench.ui/       Model Explorer + providers                     (tycho profile)
  com.vellum.workbench.dev/      Developer perspective (M10 scaffolding)        (tycho profile)
  com.vellum.workbench.app/      application, advisors, perspective, .product   (tycho profile)
  com.vellum.workbench.feature/  feature aggregating the bundles + SDK          (tycho profile)
```

Every bundle is **manifest-first**: it carries a hand-authored `META-INF/MANIFEST.MF`, so the same
`com.vellum.workbench.core` jar the reactor builds is also consumable as an OSGi bundle later.

## Default build (works here)

```sh
mvn -pl repository-rcp/com.vellum.workbench.core -am test
```

Compiles and unit-tests the workspace model against the client SDK. No Eclipse required.

## Tycho build (needs a target platform)

The `tycho` profile is **not yet wired to the Tycho build extension** — doing so, together with provisioning a
resolvable target platform and (to launch) a display, is milestone **M0/M11** work. The bundle sources, product,
feature, and `.target` are structurally complete scaffolding today. Once the Tycho lifecycle is in place the
product would build with:

```sh
mvn -Ptycho \
  -Dtarget-platform=repository-rcp/com.vellum.workbench.target/com.vellum.workbench.target.target \
  clean verify
```

> This headless sandbox cannot resolve the Eclipse p2 repositories or launch an RCP product, so the
> "empty product launches" exit criterion (M0) is verified on a developer machine or CI runner with the target
> platform available — not here.

## Status

- **M0** (scaffolding) — module + bundle skeletons, `.target`, `.product`, feature: **in place** (Tycho lifecycle wiring pending).
- **M1** (shell) — `WorkspaceModel` + events **built and tested**; advisors, Modeling perspective, and the
  Model Explorer are **written** and compile against the target platform (unverified in this sandbox).
- **M2–M11** — see the drill-downs; the `emf` and `dev` bundles are placeholders until their milestones.
