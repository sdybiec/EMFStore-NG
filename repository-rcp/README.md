# Vellum Workbench (`repository-rcp`)

The Eclipse RCP sample application for Vellum. Full design:
[`docs/design/vellum-rcp-index.md`](../docs/design/vellum-rcp-index.md) and the per-milestone drill-downs.

This module deliberately keeps **two build worlds apart** (per the M11 packaging design), so the repository
root's `mvn verify` stays green with no Eclipse target platform:

| World | What | Built by |
|---|---|---|
| **Plain Maven** | the SWT-free view-models — promoted out of here into `repository-clientkit` / `repository-clientkit-emf` (ADR 0004/0005), fully unit-tested | the default reactor (`mvn verify` at the repo root) |
| **Tycho / OSGi** | everything else here — 19 modules: the `target`, nine bundles, the SDK feature and its p2 repository, the workbench `feature`, two product repositories and three test bundles (enumerated below) | the `tycho` profile only — needs a resolvable target platform |

The default reactor builds **nothing** under `repository-rcp` — the SWT-free logic lives in `repository-clientkit`
now, and everything here is Tycho/OSGi.

## Layout

Every entry below is a `tycho`-profile module, listed in reactor order; the packaging in the right-hand column is
what decides how each is built, so it is the honest grouping. **The count is deliberately not written here** —
`sed -n '/<id>tycho<\/id>/,/<\/modules>/p' pom.xml | grep -c '<module>'` answers it, and this sentence said
"nineteen" against a reactor of twenty-two: it had already missed `com.vellum.workbench.app.tests` before ADR
0020 added two more. That is the fifth hand-maintained count to drift on this branch, after the 51 checks, the
`it/torture/` file count, the typed Windows line and the inventory header's own. The same applies to the
manifest tally further down.

```
repository-rcp/
  com.vellum.workbench.target/                    pinned Eclipse + EMF + SWTBot + the SDK jars  target-definition

  com.vellum.rcp.platform/                        OSGi bindings with no UI: a CredentialStore
                                                  over Equinox secure storage, a TrustStoreManager
                                                  in the bundle state location (ADR 0020 t3)    plugin
  com.vellum.rcp.ui/                              the RCP integration kit a third party adopts:
                                                  BackgroundWork / ViewRefresh / DisplayUiExecutor,
                                                  the merge wizard, CommitDialog, the change
                                                  tree (ADR 0020 tiers 1–3; see its README)     plugin
  com.vellum.emf.ui/                              VellumUndoAction — the EMF.Edit UI tier a
                                                  third-party editor can adopt (no workbench)   plugin
  com.vellum.workbench.emf/                       reflective editor (M2) + registry glue        plugin
  com.vellum.workbench.ui/                        Model Explorer, M4–M9 views/dialogs/wizard    plugin
  com.vellum.workbench.dev/                       Developer perspective + M10 (below)           plugin
  com.vellum.workbench.app/                       application, advisors, branding, M3 launcher  plugin
  com.vellum.workbench.minimal/                   the minimal model-editor shell — its own
                                                  application, advisors and perspective         plugin
  com.vellum.workbench.samples.extlibrary/        Extended Library sample: generator wizard +
                                                  handler over the three bundles below          plugin
  org.eclipse.emf.examples.library/               generated EMF sample — model                  plugin
  org.eclipse.emf.examples.library.edit/          generated EMF sample — item providers         plugin
  org.eclipse.emf.examples.library.editor/        generated EMF sample — editor                 plugin

  com.vellum.sdk.feature/                         what a THIRD PARTY installs: the four client
                                                  SDK bundles, com.vellum.emf.ui, the two
                                                  com.vellum.rcp.* bundles, com.vellum.ui.host
                                                  (which is NOT in this tree — see below), and
                                                  slf4j                                         feature
  com.vellum.sdk.repository/                      category.xml → the SDK p2 site + its zip,
                                                  carrying no Eclipse platform of its own       repository

  com.vellum.workbench.feature/                   bundles + the SDK + the server dist           feature
  com.vellum.workbench.product/                   .product + category.xml → Vellum Workbench    repository
  com.vellum.workbench.minimal.product/           .product → the minimal model-editor shell     repository

  com.vellum.workbench.tests/                     SWTBot against the workbench product          test-plugin
  com.vellum.workbench.app.tests/                 an OSGi FRAGMENT of com.vellum.workbench.app,
                                                  so a test can reach its package-private
                                                  members on the host's classloader             test-plugin
  com.vellum.workbench.minimal.tests/             SWTBot against the minimal product            test-plugin
  com.vellum.workbench.samples.extlibrary.tests/  headless EMF mapper tests, no UI harness      test-plugin

  emf-codegen/                                    NOT a reactor module — the standalone codegen harness that
                                                  regenerates the three org.eclipse.emf.examples.library*
                                                  bundles from extlibrary.genmodel:
                                                  mvn -f repository-rcp/emf-codegen/pom.xml -Pemf-regen generate-sources
  tools/                                          NOT a module — check-split-packages.py
```

Every bundle is **manifest-first**: it carries a checked-in `META-INF/MANIFEST.MF` rather than having one
generated, and imports the Vellum SDK bundles (`com.humanfactor.emf.repository-*`) from the target platform.
Those are no longer wrapped here — each SDK jar now carries a manifest bnd generates in the module that owns its
packages. The build takes those jars from its reactor (`workbench-sdk-jars`, which refuses one with no
`Bundle-SymbolicName`), and the IDE's `com.vellum.workbench.ide.target` reads them with `missingManifest="error"`. Every `com.vellum.*`
manifest here is hand-authored (`ls -d com.vellum.*/META-INF/MANIFEST.MF | wc -l` counts them; this sentence used
to say "the six", which stopped being true some bundles ago); the three `org.eclipse.emf.examples.library*` ones
come from the upstream EMF example and are maintained with the generated sources.

## Default build (works here)

```sh
mvn -o test        # at the repo root — builds core/client/server/clientkit/… and runs their tests
```

`repository-rcp` contributes nothing to this build.

## Tycho build (needs a target platform + a display)

> **One command, from the repository root.** `mvn -Ptycho clean verify` (or `install`) builds the client tiers,
> the workbench and every test in one reactor, and the workbench bundles take the Vellum jars from that reactor:
> every workbench module depends on `workbench-sdk-jars`, whose dependencies are those jars, and
> `target-platform-configuration` has `pomDependencies=consider`. No install first, and no way for the bundles to
> see an older jar than the tree.
>
> **The partial build still exists and still needs the install.** `-f repository-rcp/pom.xml` (and
> `-pl repository-rcp -amd`) leave the client tiers out of the reactor, so the jars come from `~/.m2`. CI and the
> release workflow build this way after their own install. A `validate`-phase check in `workbench-sdk-jars` refuses
> the build when the jar it resolved is older than its module's sources, or is not a bundle, naming the module.

The `tycho` profile is wired to the Tycho lifecycle: `tycho-maven-plugin` (the build extension that enables the
`eclipse-plugin` / `-feature` / `-repository` / `-test-plugin` packagings), `target-platform-configuration`
(resolving against `com.vellum.workbench.target`), the `com.vellum.workbench.product` repository (which
`tycho-p2-director` materializes into a runnable product per platform), and `tycho-surefire` running the SWTBot
smoke tests in a real workbench. Build the product and run the UI tests with:

```sh
xvfb-run mvn -Ptycho clean verify                 # at the repository root: everything, in one reactor
```

`xvfb-run` supplies the virtual display SWT/SWTBot need; drop it on a machine with a real display. Each of the two
`eclipse-repository` modules materializes its own product, under `com.vellum.workbench.product/target/products/`
and `com.vellum.workbench.minimal.product/target/products/` — a per-platform archive for linux/gtk, macosx/cocoa
and win32, plus the unpacked linux tree.

**Verified 2026-09-14** — this ran green end to end in an ordinary headless Linux container:

| | |
|---|---|
| Modules | **20/20** — the aggregator, the target, 9 bundles (6 hand-authored + 3 generated Extended Library), the SDK feature and its p2 repository, the workbench feature, both products, 3 test bundles |
| Tests | **93 across 48 classes, 0 failures** (`com.vellum.workbench.tests` 84/43 · `…samples.extlibrary.tests` 6/4 · `…minimal.tests` 3/1) |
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

## Importing into the Eclipse IDE

The profile gate above has a consequence the command line never shows you, and it reaches the IDE as an error
message that names neither cause:

```
Project build error: Unknown packaging: eclipse-plugin
```

**Everything Tycho is inside the `tycho` profile** — not just the plugin, but the `<modules>` list too. So a
workspace that has not activated it is one where Maven does not know these modules exist *and* does not have the
lifecycle that defines their packaging. Two things have to be true, and each fails with that same message:

1. **The `tycho` profile is active for the workspace** — *Preferences → Maven → Active Maven Profiles: `tycho`*, or
   per project under *Maven → Select Maven Profiles*.
2. **m2e can map the Tycho lifecycle** — the Tycho m2e integration (`m2e-tycho` / "Tycho Project Configurators")
   is installed.

A useful piece of evidence before you start changing settings: **the error should appear on every
Tycho-packaged module, not a few.** Don't take the list from here — this paragraph named nine workbench bundles
and a count of 13 for long enough that both were wrong (it predated `com.vellum.rcp.platform` and
`com.vellum.workbench.app.tests`, and `com.vellum.rcp.ui` has since stopped being one). Ask the tree:

```sh
grep -rl '<packaging>eclipse-' --include=pom.xml repository-rcp
```

**15 at the commit that moved the RCP kit off Tycho**, which is a dated observation and not a maintained
number. If only some of them are flagged, the difference is which projects your workspace imported as Maven
projects rather than anything about the projects themselves — the poms are uniform.

### Two bundles the SDK feature publishes are not in this directory

`com.vellum.rcp.ui` is a module of this aggregator that the *default* reactor builds (see the root POM), and
**`com.vellum.ui.host` is not under `repository-rcp` at all** — it sits at the repository root, because it is
SWT-free and Eclipse-free and putting it here would say the opposite of the thing it exists to say. It holds the
three display-thread seams `com.vellum.rcp.ui` binds (`UiExecutor`, `DirectUiExecutor`, `OneReadAtATime`), and it
reaches the workbench exactly as the client jars do: a dependency in `workbench-sdk-jars` for the build, the Maven
location in `com.vellum.workbench.ide.target` for the IDE, named in both features, and watched by the
`requireFresh` list in `workbench-sdk-jars/pom.xml`. Everything the next section says about reloading the target platform applies to it unchanged.

### The RCP kit is not a plug-in project any more, and the IDE notices first

`com.vellum.rcp.ui` became a **plain-Maven jar** (ADR 0020's delivery half), so its `META-INF/MANIFEST.MF` and
`build.properties` are gone — bnd generates the manifest into the jar at build time. PDE therefore cannot see it
as a workspace plug-in project, and the workbench bundles get it from the **target platform** instead, via the
Maven location in `com.vellum.workbench.ide.target`.

> **The IDE's target is `com.vellum.workbench.ide.target`, not `com.vellum.workbench.target.target`.** They were one
> file until the Maven build began taking the Vellum jars from its own reactor. The build's file no longer lists
> them, so a workspace with the build's file active resolves no `com.humanfactor.emf.*` bundle at all and every
> workbench project goes red at once. Open the IDE file and **Set as Active Target Platform**. The two are kept
> identical otherwise, and `SdkJarsAreBundlesTest` fails if they drift.

The consequence is a workspace full of errors that name everything except the cause:

```
Neither an available bundle nor the associated JRE export package 'com.vellum.rcp.ui'   MANIFEST.MF
The import com.vellum.rcp cannot be resolved                                            <every consumer>
BackgroundWork cannot be resolved                                                       <every call site>
```

Every one of those is downstream of a single missing jar. **The target platform can only supply the kit if the
kit is in your local Maven repository**, so:

```sh
mvn -B -ntp install -DskipTests     # needs network the first time — see the SWT note below
```

then, in Eclipse, open `com.vellum.workbench.ide.target` and **Reload Target Platform** (or
*Preferences → Plug-in Development → Target Platform → Reload*). Nothing in the workspace fixes itself until the
target is reloaded, because PDE caches the resolved bundle set.

**Two things that look like the same problem and are not:**

- `com.vellum.rcp.platform` **is** still an `eclipse-plugin` with a hand-written manifest, so it is resolved
  from the *workspace* and not the target. If its packages are unavailable, the project is simply not imported
  — it is newer than most of this tree. *File → Import → Existing Projects into Workspace*, from
  `repository-rcp/com.vellum.rcp.platform`.
- The first `mvn install` after a fresh clone needs **network access**, because SWT ships one artifact per
  OS/arch and your platform's fragment will not be in `~/.m2` yet. An offline build fails with
  `Cannot access central … in offline mode` naming an `org.eclipse.swt.*` artifact. That is the one step here
  that cannot be done offline.

**Editing the kit from the IDE now costs a round trip**: a change to `BackgroundWork` reaches the workbench
bundles only after `mvn -pl repository-rcp/com.vellum.rcp.ui install -DskipTests` and a target reload. That is a
real cost of publishing the kit as a Maven artifact and it was not written down anywhere when the change was
made.

### `Missing artifact com.humanfactor.emf:workbench-sdk-jars:pom`

Reported from a Windows workspace the day the single-reactor build landed, on exactly three projects:

```
Missing artifact com.humanfactor.emf:workbench-sdk-jars:pom:0.2.3   com.vellum.workbench.feature
Missing artifact com.humanfactor.emf:workbench-sdk-jars:pom:0.2.3   com.vellum.workbench.product
Missing artifact com.humanfactor.emf:workbench-sdk-jars:pom:0.2.3   com.vellum.workbench.minimal.product
```

Every workbench module now depends on `workbench-sdk-jars`, the `pom` module that declares the Vellum jars the
Maven build takes from its reactor. On the command line it *is* in the reactor. m2e resolves a dependency from the
workspace or from `~/.m2` only, and a root `mvn -Ptycho clean verify` installs nothing, so a workspace that never
imported the module has nowhere to find it. The command-line build is unaffected. Which projects show it depends on
how m2e handles each packaging; three is what was reported, and the fix is the same for all of them.

**Import it**: *File → Import → Existing Maven Projects*, **Root Directory** `repository-rcp/workbench-sdk-jars` (the
module, for the reason under the next heading). m2e prefers a workspace project to a repository artifact, so it stays
right as the module changes. Or install it once: `mvn -B install -DskipTests` at the root, so that the jars it
lists exist, then `mvn -B -f repository-rcp/workbench-sdk-jars/pom.xml install`, then *Maven → Update Project*.

### A plain-Maven module's API changed and the workspace is a build behind

Also not in this directory, and here because this is the section somebody reads with the Problems view open.
The error looks like a mistake in a test:

```
innerClasses cannot be resolved or is not a field    EveryCompiledClassHasTheAuxiliariesItNamesTest.java
```

It is not. `repository-integration-tests` compiles against `repository-buildscan`, and **m2e resolved that
dependency from `~/.m2` rather than from your workspace**, so the jar it compiled against predates the field.
The command line is green on the same checkout, which is the tell: javac used the reactor, Eclipse used the
installed jar.

Two fixes, and the second one is permanent:

```sh
mvn -B -ntp install -DskipTests          # refresh the installed jar, then Maven > Update Project
```

or **import `repository-buildscan` into the workspace**. m2e prefers a workspace project over a repository jar,
so once it is imported the round trip disappears for good — which is the better answer if you are editing that
module at all.

**Point the wizard at the module, not at the clone**, or the import fails on something that reads like a broken
project:

```
Invalid project description for project 'repository-parent' at 'file:/C:/…/git/EMFStore-NG'
C:\…\git\EMFStore-NG overlaps the location of another project: 'EMFStore-NG'
```

Nothing is wrong with the clone. *Existing Maven Projects* pointed at the repository root offers **every** pom
including the root aggregator, whose artifactId is `repository-parent`; Eclipse allows one project per
location, and the clone's own location is already taken by whatever project you imported it as. So in
*File → Import → Existing Maven Projects*, set **Root Directory** to the module —
`…/EMFStore-NG/repository-buildscan` — and only that module is offered. Pointed at the root instead, untick
the top-level `/pom.xml` entry and leave the module ticked; the same two moves work for any single module.

**The aggregator does not need importing for this to work.** It carries no code — it is a `<modules>` list and
the shared `pluginManagement` — and m2e resolves it as a *parent* from `~/.m2`, which the `install` above has
already put there. A workspace with one module and no aggregator is the normal shape here, not a half-done
import.

**The general rule, of which the kit paragraph above is one instance:** any plain-Maven module this reactor
builds will be resolved by the IDE from `~/.m2` unless it is in the workspace, so a change to its *API* is
invisible to the IDE until you install it. The failure always names the consumer and never the boundary —
above it was `BackgroundWork cannot be resolved` in the workbench, here it is a field in a test, and both
times the cause is one module and one `install`.

### `target/browser-src` and the Problems view

`vellum-engine-mergecore` registers `target/browser-src` as a generated source root (`build-helper:add-source`),
so m2e puts it on the Java build path and the IDE compiles it. That is intended — J2CL needs it as a source root
— and a correctly generated closure compiles cleanly.

If you see Java errors *inside* `target/browser-src`, they are real and they are not yours: the same build fails
the same way, and it is worth reading them rather than dismissing them as generated-code noise. Run

```sh
mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore clean package -DskipTests
```

and they will be gone. (Before the copy step learned to empty its own output directory, narrowing the closure's
include/exclude set left the dropped file behind there forever — see the comment at the top of that module's
`pom.xml`.)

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
  The bundle also carries the operator-facing user management the perspective hosts — `UserManagementView` over an
  `OperatorSession`, with `OperatorSignInDialog` and `UserCredentialsDialog`.
- **M11** — product materialization (`tycho-p2-director`) + SWTBot UI tests: **authored**, run under `-Ptycho`.

Two things in the tree sit outside the milestone numbering, and both build and test under `-Ptycho`:

- **The minimal model-editor shell** (`com.vellum.workbench.minimal`) — a second, deliberately small RCP application
  with its own advisors and editor perspective, materialized as its own product and covered by its own SWTBot tier.
  It exists so the model-editor surface can be exercised without the full workbench around it.
- **The Extended Library sample** (`com.vellum.workbench.samples.extlibrary` + the three generated
  `org.eclipse.emf.examples.library*` bundles) — a wizard and handler that generate the classic EMF sample into the
  workspace. Its test bundle is the one non-UI tier here: it drives `EmfModelMapper` over the generated model with
  `useUIHarness=false`, so it passes with no display at all.
