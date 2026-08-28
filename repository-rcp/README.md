# Vellum Workbench (`repository-rcp`)

The Eclipse RCP sample application for Vellum. Full design:
[`docs/design/vellum-rcp-index.md`](../docs/design/vellum-rcp-index.md) and the per-milestone drill-downs.

This module deliberately keeps **two build worlds apart** (per the M11 packaging design), so the repository
root's `mvn verify` stays green with no Eclipse target platform:

| World | What | Built by |
|---|---|---|
| **Plain Maven** | the SWT-free view-models — promoted out of here into `repository-clientkit` / `repository-clientkit-emf` (ADR 0004/0005), fully unit-tested | the default reactor (`mvn verify` at the repo root) |
| **Tycho / OSGi** | the bundles (`app`, `ui`, `emf`, `dev`), the `feature`, the `product` repository, the `tests` bundle, and the `target` | the `tycho` profile only — needs a resolvable target platform |

The default reactor builds **nothing** under `repository-rcp` — the SWT-free logic lives in `repository-clientkit`
now, and everything here is Tycho/OSGi.

## Layout

```
repository-rcp/
  com.vellum.workbench.target/   .target — pinned Eclipse + EMF + SWTBot + wrapped SDK   (tycho profile)
  com.vellum.workbench.emf/      reflective editor (M2) + metamodel registry glue        (tycho profile)
  com.vellum.workbench.ui/       Model Explorer, M4–M9 views/dialogs/wizard/actions       (tycho profile)
  com.vellum.workbench.dev/      Developer perspective + diagnostic views (M10)           (tycho profile)
  com.vellum.workbench.app/      application, advisors, perspective, branding             (tycho profile)
  com.vellum.workbench.feature/  feature aggregating the bundles + wrapped SDK            (tycho profile)
  com.vellum.workbench.product/  .product + category.xml → materialized runnable product  (tycho profile)
  com.vellum.workbench.tests/    SWTBot UI smoke tests (eclipse-test-plugin)              (tycho profile)
```

Every bundle is **manifest-first**: it carries a hand-authored `META-INF/MANIFEST.MF`, and imports the Vellum SDK
from the target platform's bnd-wrapped bundles (`com.humanfactor.emf.repository-*`).

## Default build (works here)

```sh
mvn -o test        # at the repo root — builds core/client/server/clientkit/… and runs their tests
```

`repository-rcp` contributes nothing to this build.

## Tycho build (needs a target platform + a display)

The `tycho` profile is wired to the Tycho lifecycle: `tycho-maven-plugin` (the build extension that enables the
`eclipse-plugin` / `-feature` / `-repository` / `-test-plugin` packagings), `target-platform-configuration`
(resolving against `com.vellum.workbench.target`), the `com.vellum.workbench.product` repository (which
`tycho-p2-director` materializes into a runnable product per platform), and `tycho-surefire` running the SWTBot
smoke tests in a real workbench. Build the product and run the UI tests with:

```sh
xvfb-run mvn -Ptycho -pl repository-rcp -amd clean verify
```

`xvfb-run` supplies the virtual display SWT/SWTBot need; drop it on a machine with a real display. The materialized
products land under `com.vellum.workbench.product/target/products/`.

**Verified 2026-08-28** — this ran green end to end in an ordinary headless Linux container:

| | |
|---|---|
| Modules | **17/17** — target, 8 bundles, 3 generated Extended Library bundles, feature, both products, 3 test bundles |
| Tests | **76 across 39 classes, 0 failures** (`com.vellum.workbench.tests` 70 · `…samples.extlibrary.tests` 6 · `…minimal.tests` 3) |
| Wall time | ~3 min with a warm `~/.m2` |

Three requirements, and each fails in its own recognisable way:

- **JDK 21.** The pinned Eclipse 2025-09 platform ships `org.apache.lucene.analysis-common` with a hard
  `osgi.ee JavaSE-21`, so an older JDK fails during *target resolution*, before anything compiles.
- **Reachable `download.eclipse.org`.** p2 serves the jarred forms — probe `p2.index` and `compositeArtifacts.jar`,
  not the `.xml` variants, which 404 by design and make a working mirror look unreachable.
- **A display.** Without one the two SWTBot tiers fail at `tycho-surefire` with exit code 13 and
  `SWTError: No more handles [gtk_init_check() failed]` in
  `com.vellum.workbench.tests/target/work/data/.metadata/.log`. That is environmental; the bundles and products
  still build. The non-UI bundle (`…samples.extlibrary.tests`) passes with no display at all.

> Nothing here is gated on a developer workstation. The profile is off by default because it costs a p2 fetch and a
> display, not because the tree is scaffolding — it builds, tests, and materializes runnable products today.

## Status

- **M0/M1** (scaffolding + shell) — advisors, Modeling perspective, Model Explorer, branding, `.product`, feature,
  `.target`, and the Tycho lifecycle: **in place**. The SWTBot smoke test asserts the shell launches with its views
  and the Vellum menu.
- **M2** — reflective EMF editor + metamodel registry (registry core unit-tested in `repository-clientkit-emf`).
- **M3** (Local server) — **Start/Stop Local Vellum** on the Vellum menu over the kit's `LocalServerController`;
  `ChildProcessServerLauncher` spawns the bundled server as a child JVM (ADR 0001, no OSGi link to the server),
  polls `/readyz`, and auto-connects as `admin/admin`. The **product build bundles the server dist** at
  `<install>/server/` — the feature copies the minimal runtime (`repository-server` + `repository-core` + `slf4j-api`;
  child pins the JDK HTTP provider) via `maven-dependency-plugin` and installs it as a **root file**
  (`root.folder.server`). A dev launch from Eclipse instead sets `-Dvellum.server.dist=<dir|classpath>` (or
  `VELLUM_SERVER_DIST`). The child-launch contract and the assembled dist are verified against the real launcher (`/readyz`=200).
- **M4–M9** — Model Repositories + Connect, Commit/Update dialogs, Merge Wizard, History Browser, Permissions,
  navigator attachment actions — each over the headless-tested kit view-models.
- **M10** (Developer perspective) — Change-Package Inspector (semantic / raw-wire / canonize), Sync Trace (live ring
  buffer + NDJSON export), and read-only Server Status (`/metrics` + operator readiness/quotas/audit) over the kit's
  `ChangePackageInspector`/`DiagnosticsRecorder`; enabled by a unit-tested `RepositoryHttpClient.baseUri()` accessor.
- **M11** — product materialization (`tycho-p2-director`) + SWTBot UI tests: **authored**, run under `-Ptycho`.
