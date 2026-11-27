# ADR 0010 — Adding Eclipse platform features to the Workbench without split packages

- **Status:** **Accepted — all four phases built.** Phase 2's last item, the redundant `Require-Bundle` on the
  bnd-wrapped SDK, is now gone from **all seven** RCP bundles rather than the four this ADR names, and the lint
  holds the invariant. The split `org.eclipse.ui*` trio-plus-one stays a permanent `Require-Bundle` exception, and
  a Tycho resolve remains the only complete check — it found two more dependencies the lint cannot see.
- **Date:** 2026-08-16
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0001](0001-repository-module-split.md) (the client/server module split and the SPI-seam discipline
  this extends to the platform boundary),
  [ADR 0004](0004-offline-client-kit.md) / [ADR 0005](0005-client-kit-emf-layer.md) (the SWT-free view-models the
  workbench consumes as bnd-wrapped bundles),
  [vellum-rcp-index.md](../design/vellum-rcp-index.md) (the RCP application and its packaging),
  `repository-rcp/com.vellum.workbench.target/*.target` (the pinned target platform this ADR curates)

---

## Context

The Vellum Workbench is an Eclipse RCP application (`repository-rcp`) built with Tycho over a pinned target platform.
Twice now, adding a *base* Eclipse platform feature has run aground on **split-package** errors, and the fallout is
concrete: the workbench cannot take advantage of ordinary platform facilities — the motivating one is **platform
logging** — and instead routes background diagnostics through the JDK `System.Logger`
([`ModelRepositoriesView`](../../repository-rcp/com.vellum.workbench.ui/src/com/vellum/workbench/ui/ModelRepositoriesView.java)
uses `System.getLogger(...)`, which Equinox forwards to the OSGi log) to sidestep the platform-logging stack entirely.
That works, but it is a workaround standing in for a decision, and the underlying fragility blocks every future feature,
not just logging.

The cause is an **asymmetry in how the workbench takes its two kinds of dependency**, visible directly in the bundle
manifests:

- **The Vellum SDK is consumed by *package*.** The plain-Maven jars (`repository-core` / `repository-client` /
  `repository-clientkit` / `repository-clientkit-emf`) are bnd-wrapped into OSGi bundles by the target's Maven
  location (`missingManifest="generate"`), and the workbench bundles pull them in with **`Import-Package`**
  (`com.humanfactor.emf.repository.merge`, `.model`, `.operation`, …). This is the split-package-safe model, and it
  already works in both the PDE target editor and the Tycho CLI.
- **The Eclipse platform is consumed by *bundle*.** Every workbench manifest does
  `Require-Bundle: org.eclipse.core.runtime, org.eclipse.ui, org.eclipse.jface, org.eclipse.swt, …`. This is the
  split-package-*prone* model.

The Eclipse platform ships **split packages by design** — one package exported from several bundles (the
`org.eclipse.core.runtime` compatibility surface spread across `equinox.common` + `core.runtime` + `core.jobs` +
`equinox.registry`; the `org.eclipse.ui` / `ui.workbench` overlap; `jface.text` / `org.eclipse.text`). `Require-Bundle`
imports a required bundle's **entire** export signature, re-exports included, so adding one feature can introduce a
*second* provider of a package the graph was already seeing. OSGi tolerates many such splits unevenly; the PDE/bnd
analyzer flags them; and where the same artifacts land on the JVM **module path** the split becomes a hard JPMS error.

Two failure surfaces share this one root cause, and conflating them has muddied past diagnosis:

1. **OSGi/PDE split package.** Equinox runs on the classpath and resolves `Require-Bundle` ordering, but resolution
   turns non-deterministic and the analyzer complains. Most of the historical pain is here.
2. **True JPMS split package.** A fatal JVM error ("package `P` in both module `A` and `B`"), which fires only when
   artifacts sit on `--module-path` as named/automatic modules — the plain-Maven reactor and some `tycho-surefire`
   configurations, not the Equinox runtime itself. The SDK jars carry no `Automatic-Module-Name` today, so they are
   filename-derived automatic modules *if* something puts them on the module path.

So the asymmetry *is* the problem: the SDK side is clean because it is imported by package; the Eclipse side is fragile
because it is required by bundle, and a new feature widens the `Require-Bundle` closure until two exporters of one
package collide. There is also a small existing inconsistency that points at the fix —
[`com.vellum.workbench.ui`](../../repository-rcp/com.vellum.workbench.ui/META-INF/MANIFEST.MF) both `Require-Bundle`s
`com.humanfactor.emf.repository-clientkit` *and* `Import-Package`s the SDK packages; the `Require-Bundle` half is
redundant.

## Decision

Adopt an **Import-Package-first** posture for the workbench, backed by three reinforcing practices, **without changing
the SDK side** (which is already package-oriented):

1. **Consume Eclipse platform packages by `Import-Package`, not `Require-Bundle`.** Convert the workbench manifests so
   platform APIs are taken by package; keep `Require-Bundle` only by *exception*, for the few APIs that genuinely need
   it (extension-registry contributions keyed by bundle, `Bundle-Localization`, buddy classloading).
2. **Treat the pinned target platform as the firewall.** Add new capability as **minimal individual bundles (IUs)**,
   not umbrella `*.feature.group`s; exclude the known split-package offenders (`org.eclipse.*.compatibility*`); keep
   the closure explicit so no feature silently widens it.
3. **Quarantine unavoidable bundle-coupled platform code behind one thin platform-services bundle.** Where a feature
   truly needs `Require-Bundle`, one workbench bundle owns that coupling and re-exposes a small Vellum-owned interface;
   the rest of the workbench keeps its clean `Import-Package` graph. This is ADR 0001's SPI-seam discipline applied to
   the platform boundary.

And as a standing guardrail: **keep the Equinox runtime on the classpath** (the unnamed module), so splits stay an OSGi
resolution concern Equinox handles rather than a fatal JVM error, and never push wrapped bundles onto `--module-path`
in the product launcher or `tycho-surefire`.

For the motivating case, **platform logging is delivered via the OSGi `LogService`** (`org.osgi.service.log`, consumed
by `Import-Package` + Declarative Services) behind a small `PlatformLog` adapter — real platform logging with no
`Require-Bundle: org.eclipse.core.runtime` and no graph widening.

## Options considered

### A. Stay minimal — the status quo (route around the platform)

Keep `System.Logger`, avoid features that pull split-prone bundles, live with the reduced platform surface (no Problems
view, no Error Log view). **Rejected as the steady state:** it is a per-feature workaround, not a policy; each new
platform want re-litigates the same problem, and the product is permanently poorer than a normal RCP app for no
architectural gain. Retained only as the fallback when a specific feature cannot be imported cleanly.

### B. `Import-Package` for the Eclipse platform (the chosen core lever)

Take exactly the packages used, from whichever bundle provides them; a second provider of an *unused* split package
never enters the graph, and a bundle can no longer accidentally re-export one. Matches how the SDK is already consumed,
and satisfies **both** failure surfaces at once because it aligns with OSGi best practice *and* JPMS's
package-ownership rule. **Chosen.** Trade-off: more verbose manifests (bnd/PDE generate the header), and a residue of
APIs that still need `Require-Bundle` — handled by exception, not by default.

### C. Target-platform curation (chosen, complementary)

Add minimal IUs rather than feature groups; `includeDependencyDepth="none"` (as the Maven SDK location already uses)
with transitive bundles added deliberately; exclude `*.compatibility*` fragments. **Chosen** as the firewall that keeps
a split from ever entering the resolve. Trade-off: manual curation; missing bundles surface at resolve time rather than
runtime (a feature, not a bug — it is reviewable).

### D. Platform-services adapter bundle (chosen for the residue)

One bundle owns the heavy `Require-Bundle` platform bits and re-exposes a Vellum interface; the split-package blast
radius is contained to it. **Chosen** for the exception cases. Trade-off: one adapter per bundle-coupled feature, and a
layer of indirection — the same trade Vellum already makes for `System.Logger` and its SPI seams.

### E. OSGi services over bundle-coupled platform APIs (chosen for logging; a pattern beyond it)

`LogService` via `Import-Package` + Declarative Services gives platform logging with no `core.runtime` `Require-Bundle`;
the same "wire by contract, not by bundle" idea generalizes to other services. **Chosen** as the concrete logging
recipe. Trade-off: `LogService` is lower-level than ILog's Eclipse ergonomics — pair it with the D adapter
(`PlatformLog`) when ILog conventions are wanted.

### F. Launch/test module model (chosen as a guardrail)

Pin the Equinox runtime to the classpath; reserve `--module-path` for genuinely modular subsystems (CLI/server);
add `Automatic-Module-Name` to the SDK jars only where modular consumption is intended, keeping RCP consumption
classpath-based. **Chosen** as the guardrail that makes true JPMS splits structurally impossible in the RCP tier.
Trade-off: the RCP tier forgoes JVM-level strong encapsulation — acceptable, since Equinox provides its own.

### G. Full modularization — ship the workbench as JPMS modules

Add `module-info.java` throughout and run on the module path. **Rejected:** Eclipse/Equinox is not a JPMS runtime; this
fights the platform, offers no benefit the OSGi module layer does not already give, and would multiply split-package
conflicts rather than remove them.

## Consequences

**Positive**
- **New platform features stop being crises.** Import-by-package plus a curated target means adding a feature is a
  reviewed, local change, not a graph-wide resolution gamble — the workbench can finally take ordinary platform
  facilities (logging first).
- **One rule fixes both failure surfaces.** `Import-Package` satisfies the OSGi analyzer and JPMS's package-ownership
  rule together, so the "is this OSGi or JPMS?" ambiguity stops mattering for the fix.
- **The platform boundary gains the same discipline as the rest of Vellum.** A `PlatformLog`-style adapter over
  `LogService` is the SPI-seam pattern (ADR 0001) reaching the Eclipse edge; coupling is contained, not spread.
- **Reproducibility is preserved.** The target stays pinned and every added bundle is explicit, so the PDE target and
  the Tycho CLI keep resolving identically.

**Costs / risks**
- **Manifest verbosity and migration effort.** Converting `Require-Bundle` to `Import-Package` across the bundles is
  mechanical but touches every manifest; the exception list (registry/localization/buddy) must be found, not assumed.
- **Curation discipline is ongoing.** The firewall only holds if new features keep being added as minimal IUs; an
  umbrella feature group slipped in later re-opens the door.
- **`LogService` is not ILog.** Teams wanting Eclipse logging conventions need the adapter; a bare `LogService` is
  coarser.
- **The split packages are upstream and unfixable.** This ADR avoids *importing* them; it cannot remove them from the
  platform, so the discipline is permanent, not a one-time cleanup.

**Neutral / watch-items**
- **Decide per occurrence which surface an error is.** A future split may be the PDE analyzer flagging an OSGi split or
  a real module-path collision; the guardrail (F) should make the latter rare, and knowing which one you have tells you
  whether to fix the manifest (B) or the launch model (F).
- **CI parity.** A split that appears only in the IDE target or only in the Tycho CLI is the nastiest trap; the
  existing Maven-location wrap already aligns them and must stay that way as bundles are added.

## Implementation phases

The ADR recorded the posture and authorized four concrete, independently-shippable follow-ups; **all four have since
shipped**, each one annotated below with what a resolve corrected along the way. Smallest first:

1. **Prove the pattern on logging. — DONE.** `com.vellum.workbench.ui.logging.PlatformLog` adapts the OSGi
   `org.osgi.service.log` Log Service, added to the `ui` bundle by `Import-Package` (`org.osgi.service.log`,
   `org.osgi.framework`) with **no `Require-Bundle`** — the concrete proof of the pattern. The `ui` bundle's three
   `System.Logger` call sites (`WorkspaceContentProvider`, `ConflictPolicyService`, `ModelRepositoriesView`) now log
   through it. Two deliberate refinements of the sketch: the workbench has no Declarative Services, so the
   `LoggerFactory` is resolved via `FrameworkUtil` rather than DS (still pure `Import-Package`); and it degrades to
   `System.Logger` when no log service is present, so a call is always safe. Rolling the same conversion across
   `app` / `emf` / `dev` is folded into phase 2.

   **What the proof did not check, found 2026-11-27.** It never looked in the log. `PlatformLog` named each OSGi
   logger after its class, and Equinox's log writer takes entries of every level only from its own logger name,
   `org.eclipse.equinox.logger`, and only errors from any other. So from the roll-out below until that date no INFO or
   WARN line from the workbench reached the `.log` file or the Error Log view, including the ones the roll-out moved
   off `Platform.getLog(...).log(new Status(...))`, which had. Errors were unaffected. `PlatformLog` now logs under
   Equinox's name, attributed to the caller's bundle with the class name leading the message, and
   `WhatPlatformLogWritesReachesTheLogFileTest` reads the file to check both levels.
2. **Convert one bundle to `Import-Package` — DONE, including the SDK half.** Migrate `com.vellum.workbench.ui`
   (dropping the redundant `Require-Bundle: com.humanfactor.emf.repository-clientkit`), establish the exception list,
   then roll the same conversion across `app` / `emf` / `dev`. The platform half and the logging roll-out are recorded
   below; **the SDK half — the parenthesis in this phase's own sentence — was the last thing outstanding, and it is
   described in its own note at the end of this phase.**

   **Logging roll-out — DONE.** Every `System.Logger` and every `Platform.getLog(...).log(new Status(...))` call in the
   workbench now goes through `PlatformLog`: `app` (`WorkbenchApplication`, `AwtFontPrewarm`, `UiFreezeWatchdog`,
   `StartLocalServerHandler`, `LocalServerReaper`) and `emf` (`MetamodelStartup`, `TreeProfiler`,
   `RegisterMetamodelHandler`); `dev` had none. This removed the direct `ILog`/`IStatus` coupling from the `emf`
   logging path and let `app` shed its now-unused `Import-Package: org.osgi.framework`. Bundles that still use
   `org.eclipse.core.runtime` for non-logging APIs (`emf`'s content-type registry and `Platform.getStateLocation`;
   `app`'s `Platform`/`URIUtil`) keep that `Require-Bundle` — trimming it is the migration part, not the logging part.

   **`Require-Bundle` → `Import-Package` migration — DONE, validated by a Tycho resolve.** Every `org.eclipse.*`
   platform `Require-Bundle` across the four bundles (`ui`, `app`, `emf`, `dev`) is converted to `Import-Package` of the
   exact packages each bundle uses; the `Require-Bundle`s left are our own RCP bundles (`com.vellum.workbench.ui`,
   and the SDK bundle `com.humanfactor.emf.repository-clientkit` until the SDK note below removed it) plus one platform
   exception, `org.eclipse.ui` — see the split-package note
   below. Method: enumerate each bundle's `org.eclipse.*` imports, then hunt the implicit dependencies static
   `import` analysis misses — functional-interface SAMs used via lambda (`org.eclipse.swt.events` for `addModifyListener`
   in `ui`; `org.eclipse.jface.operation`'s `IRunnableWithProgress` in `emf`) and types named only through a method
   chain (`org.eclipse.ui.progress`'s `IProgressService` in `emf`).

   **A PDE/Tycho resolve confirmed the lesson that static analysis is insufficient.** The first migration pass had
   dropped `org.eclipse.core.runtime` from `ui`/`dev` as "unused," but the resolve failed: `IAdaptable` is a *transitive
   supertype* of every view class (`ViewPart` → `IWorkbenchPart` → `IAdaptable`), so dropping `core.runtime` broke the
   whole `ViewPart` hierarchy and cascaded into `emf`'s casts/`instanceof` against `ui`'s view subclasses. Four implicit
   deps only a resolve surfaces were added back as explicit `Import-Package`s: `org.eclipse.core.runtime` (`IAdaptable`
   supertype) in `ui` and `dev`; `org.eclipse.swt.graphics` (`Device.isDisposed()`) in `dev`; `org.eclipse.jface.preference`
   (`IPreferenceStore.getBoolean` via a preferences accessor) and `org.eclipse.osgi.service.datalocation` (`Location`, the
   return type of `Platform.getInstanceLocation()`/`getInstallLocation()`) in `app`. Confirming the ADR's own warning:
   the RCP tree is Tycho-only and does not build in the headless reactor, so an authored manifest MUST be validated by a
   Tycho resolve — the implicit-dependency hunt is thorough but a resolve is the only complete check, which is exactly
   what phase 4 automates.

   **Split-package correction — `org.eclipse.ui` stays on `Require-Bundle` by exception.** A second resolve pass surfaced
   the sharpest limit of the Import-Package-first rule, and it refines this ADR's thesis. The rule "consume platform
   packages by `Import-Package`" is split-safe **only when the target platform has a single exporter of that package.**
   Three packages violate that precondition: the Eclipse platform *itself* ships `org.eclipse.ui`, `org.eclipse.ui.part`,
   and `org.eclipse.ui.dialogs` **split across two bundles** — `org.eclipse.ui.workbench` (RCP tier) and
   `org.eclipse.ui.ide` (IDE tier). Our target pulls both, via `org.eclipse.rcp.feature.group` and
   `org.eclipse.platform.feature.group` respectively (e.g. `FileEditorInput` lives in package `org.eclipse.ui.part` but
   bundle `org.eclipse.ui.ide`). Importing those three *by package* is therefore ambiguous, and JDT's module graph reports
   `The package org.eclipse.ui is accessible from more than one module: org.eclipse.ui.ide, org.eclipse.ui.workbench` —
   then refuses to bind **any** type in them, cascading into "`ViewPart` cannot be resolved," "`createPartControl` must
   override," "hierarchy inconsistent," and every `getSite()`-undefined error across all `ViewPart` subclasses.

   This is the case ADR 0001's SPI discipline and this ADR's own exception clause exist for: a package the platform ships
   split, with both exporters in the target, is a **genuine `Require-Bundle` exception** — naming the one bundle
   (`Require-Bundle: org.eclipse.ui`, the workbench) is the disambiguator, exactly the coupling `Import-Package` cannot
   express. The fix, applied to all four bundles: `org.eclipse.ui` added to `Require-Bundle`; the split packages removed
   from `Import-Package` (only the ones each bundle uses). The split set is empirical — each entry was confirmed by a
   Tycho resolve failing on it — and grew to four: `org.eclipse.ui`, `org.eclipse.ui.part`, `org.eclipse.ui.dialogs`,
   and `org.eclipse.ui.actions` (`ActionFactory` in the workbench, IDE actions like `BuildAction` in `org.eclipse.ui.ide`;
   this one only surfaced when the `app` bundle reached the compiler). Every
   *other* single-exporter `org.eclipse.ui.*` package (`handlers`, `services`, `plugin`, `preferences`, `actions`,
   `application`, `commands`, `progress`) stays on `Import-Package`. Note this is the mirror image of the failure
   Require-Bundle usually causes — here `Require-Bundle` *resolves* a split that blanket `Import-Package` *exposed*.

   One more package needed the same treatment for a subtler reason, and only a Tycho resolve exposed it:
   `org.eclipse.ui.views.properties` (emf's property-sheet page). It has a single exporter, so the IDE's JDT compiler
   bound it by `Import-Package` without complaint — but its API `uses` the split `org.eclipse.ui.part`
   (`IPropertySheetPage extends IPage`), and Tycho's OSGi resolver, which enforces `uses` constraints JDT ignores,
   could not wire a by-package import consistently across that split (`Unresolved requirement: Import-Package:
   org.eclipse.ui.views.properties`, with the resolver's "trying harder by keeping uses information" retry as the
   tell). `emf` takes it via `Require-Bundle: org.eclipse.ui.views` instead — that bundle's own view of
   `org.eclipse.ui.part` is the workbench's, matching `emf`'s. The general rule: a package that *uses* a split package
   inherits the split's ambiguity, so it follows the same Require-Bundle exception. **This split is structural, so the exception is permanent —
   phase 3 confirmed it and corrected an earlier guess.** No workbench code uses `org.eclipse.ui.ide`, but the M11 UI-test
   bundle (`com.vellum.workbench.tests`) uses `org.eclipse.swtbot.eclipse.finder.SWTWorkbenchBot`, whose bundle
   `Require-Bundle`s `org.eclipse.ui.ide` — so the IDE tier is legitimately in the target and cannot be curated away. Both
   exporters of the trio are always present; `Require-Bundle: org.eclipse.ui` is the standing answer, not a stopgap.

   **The SDK half — DONE, and across seven bundles rather than four.** `Require-Bundle` on a bnd-wrapped SDK bundle is
   gone from every RCP bundle; each one now names the SDK packages it uses in `Import-Package` (`ui` +12, `app` +3,
   `emf` +4, `dev` +2, `samples.extlibrary` +1, `samples.extlibrary.tests` +2, `tests` +26). The three beyond this
   phase's named four are outside its wording and inside its posture: the rule is "the SDK is consumed by package", and
   leaving three bundles out would have left the thing phase 2 is about still true of them. The `Require-Bundle`s that
   remain are our own *RCP* bundles plus the `org.eclipse.ui` exception.

   **A resolve found two dependencies the lint cannot see, and the error shape was new.** The 24 packages
   `com.vellum.workbench.tests` names in a Java `import` were not enough: the Tycho compile failed with **ten
   `Access restriction: The method 'X.m(...)' is not API`** errors naming `DiagnosticBundle.entries()` and five
   `RepositoryHttpClient` methods. Both declaring types live in packages the source never imports —
   `com.humanfactor.emf.repository.clientkit.diag` and `.transport.http.client` — because both are reached through a
   method chain (`…diagnostics()`, `session.client()`) whose receiver is named only by inference. This is the same
   lesson phases 2 and 3 learned about the platform, arriving in a different disguise: an unimported SDK package does
   not fail as `Unresolved requirement`, because the bnd-wrapped jar is still on the compile classpath — it fails as an
   **access restriction attributed to the method**, which reads like an encapsulation complaint about the SDK rather
   than a missing manifest line. Worth naming, because that message does not contain the word "package" and the next
   person to see it will not connect it to a manifest they just edited.

   **Verified by the authoritative check, not the lint.** `python3 repository-rcp/tools/check-split-packages.py` is OK
   over 7 bundles, and `xvfb-run -a mvn -B -ntp -Ptycho -f repository-rcp clean verify` is BUILD SUCCESS with
   **93 tests, 0 failures, 0 errors, 0 skipped** (84 in `com.vellum.workbench.tests`, 6 in
   `samples.extlibrary.tests`, 3 in `minimal.tests`) — the SWTBot tiers the CI resolve stage skips for want of a
   display. What this cannot say is anything about the *runtime* wiring of the two newly-named packages beyond what
   those 93 tests exercise: the resolve proves the manifests are satisfiable and the SWTBot run proves the bundles
   start and drive a workbench, which is a stronger statement than a compile but not a statement about every code path
   that now crosses the seam by import rather than by bundle.
3. **Curate the target's excludes — DONE (bounded by a resolve).** The `.target` header now documents the split-package
   firewall, the IU convention, and the `*.compatibility*` exclusion rule where it is enforced. The genuine curation
   win: fold the redundant `eclipse/updates/4.37` location into `releases/2025-09` (Eclipse 2025-09 *is* platform 4.37,
   so one release repo serves both), leaving two repositories (2025-09 + SWTBot) instead of three.
   **A first pass overreached and a Tycho resolve corrected it — the phase-4 guard working as designed.** That pass also
   dropped `org.eclipse.platform.feature.group` as a "redundant umbrella" and named just `org.eclipse.ui.views` for the
   one platform-tier package the workbench imports (`org.eclipse.ui.views.properties`, emf's `ReflectiveModelEditor`).
   The resolve rejected it: `org.eclipse.ui.views.properties` had **no exporter** — the standalone IU did not
   materialize in Tycho's planner — and the `emf` bundle failed to resolve (`Unresolved requirement: Import-Package:
   org.eclipse.ui.views.properties`). So `org.eclipse.platform.feature.group` is **retained**: it reliably provides the
   property-sheet package and the broader platform surface `dev`/`app`/`tests` also need. The lesson refines this ADR:
   target curation is real but bounded — you cannot always shrink an umbrella to a hand-picked IU set without a resolve
   to prove co-installability, and the split it carries is handled by the `Require-Bundle: org.eclipse.ui` exception,
   not by excluding the IDE tier (SWTBot needs it regardless). The `ui` bundle compiled cleanly in the same resolve,
   confirming that exception against a real target.

   **Retaining the umbrella forced the execution environment to JavaSE-21 — a second resolve made that call for us.**
   The pinned 2025-09 / 4.37 platform ships `org.apache.lucene.analysis-common 10.2.2` (via `org.eclipse.help.base`,
   under `org.eclipse.platform.feature.group`) with a hard `osgi.ee JavaSE-21` requirement, so under the original
   `JavaSE-17` context the whole platform feature was unresolvable (`requires 'osgi.ee; JavaSE 21' but it could not be
   found`). With the umbrella retained, the target's `executionEnvironment` (in `repository-rcp/pom.xml`) and the
   workbench bundle BREEs move to `JavaSE-21`, and the RCP tree builds with a JDK 21; the plain-Maven SDK stays
   `release 17` (17 bytecode loads on a 21 runtime, wrapped unchanged), so only the RCP build JDK and CI move. This is
   the cost of a full-platform RCP app on a modern Eclipse release, and cheaper than shrink-wrapping a bespoke IU set
   the next platform bump would re-break.
4. **CI guard — DONE.** The `rcp-resolve` workflow (`.github/workflows/rcp-resolve.yml`) gates every push and PR with
   two stages. First a fast, offline **manifest-hygiene lint** (`repository-rcp/tools/check-split-packages.py`) that
   encodes this ADR's invariant directly — no split-trio package may appear in any `Import-Package`, a bundle whose
   source uses the trio must name `org.eclipse.ui` in `Require-Bundle`, and every imported platform package is provided
   — so the common regression fails in seconds with a readable message (the bnd `-split-package:=error` spirit, runnable
   by hand). A fourth rule was added when phase 2's SDK half closed, and it is a *pair*: no `Require-Bundle` may name a
   `com.humanfactor.emf.repository*` bundle, **and** every SDK package a bundle's source imports must appear in its
   `Import-Package`. Only the pair is a rule — forbidding the `Require-Bundle` alone would move the breakage to the
   resolve, which is slower and reports it as an access restriction rather than a missing line. The rule exists because
   nothing failed while four bundles broke it, so nothing would have noticed the fifth. Both halves were falsified: with
   the SDK `Require-Bundle` re-added to `ui` the lint reds on the first half; with `clientkit.sync` deleted from `ui`'s
   `Import-Package` while its source still imports it, on the second.

   **Which bundles the lint checks is derived rather than listed**, and that was not true until it had cost something.
   The script carried a hand-maintained list of seven that had gone three bundles short, and one of the three —
   `com.vellum.workbench.minimal` — was in live breach of the fourth rule, taking `repository-clientkit` by
   `Require-Bundle`, while the lint reported OK and the resolve passed (the `Require-Bundle` does supply the packages,
   so nothing turned red). A list naming the bundles a rule applies to is a second place for the rule to be wrong. The
   script now walks `repository-rcp/` for our own bundles, which is what "every bundle" above always meant.

   **Fragments are resolved against their host's headers**, which the first version of that walk skipped. A fragment
   is loaded by its host's classloader and has no `Import-Package` or `Require-Bundle` of its own to speak of, so a
   per-bundle rule 3 or 4 demands headers that must *not* be there and reds a correct manifest; for a fragment the
   coverage sets are the union of its own headers and its host's. Two asymmetries are deliberate: rule 4's first
   half is checked against the fragment's **own** `Require-Bundle`, because a host taking the SDK by bundle is the
   host's violation and naming it twice points a reader at a manifest that cannot fix it; and an **unresolvable**
   `Fragment-Host` is an error rather than a skip, since a fragment whose host is not one of our bundles has no
   computable coverage and an OK for it would be vacuous. All four are falsified — an SDK package the fragment's
   source imports and its host does not reds the fragment; removing that package from the *host* reds both; a
   host-taken SDK `Require-Bundle` reds exactly once; a bogus `Fragment-Host` reds with its own message. The OK
   line names each fragment and the host it was resolved against.

   Then the authoritative stage: a **Tycho resolve + compile** of the whole `-Ptycho` reactor against the
   pinned `.target`, which is the only complete check — it catches the split (`accessible from more than one module`),
   the transitive supertype (`IAdaptable` via `ViewPart`), and method-chain return types that no static pass can see.
   Compiling every bundle is the resolve assertion, and it runs with `-DskipTests` so that a resolve failure and a test
   failure are different red steps. **The UI tests are no longer skipped.** They were, for the whole life of this
   workflow, on the grounds that they "need a display" — `xvfb-run` supplies one, and that had never been tested; a
   third step now runs them. This closes the loop the phases-1–3 notes kept deferring to "validate with a resolve":
   that resolve now runs in CI on every change.

## References

- Manifests (the asymmetry): `repository-rcp/com.vellum.workbench.{ui,app,emf}/META-INF/MANIFEST.MF`
- Target platform (the firewall): `repository-rcp/com.vellum.workbench.target/com.vellum.workbench.target.target`
- Feature composition: `repository-rcp/com.vellum.workbench.feature/feature.xml`
- CI resolve guard (phase 4): `.github/workflows/rcp-resolve.yml`
- Manifest-hygiene lint (phase 4): `repository-rcp/tools/check-split-packages.py`
- Current logging workaround: `repository-rcp/com.vellum.workbench.ui/src/com/vellum/workbench/ui/ModelRepositoriesView.java`
- Seam discipline this extends: [ADR 0001](0001-repository-module-split.md)
