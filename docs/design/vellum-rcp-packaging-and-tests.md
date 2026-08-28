# Vellum Workbench — Drill-down: Packaging & Tests (M11)

- **Status:** SWTBot UI tier landed — `com.vellum.workbench.tests` now carries, over a shared `WorkbenchBotTest`
  harness: the shell smoke test (M0/M1), Vellum + EMF menu structure (M4/M5/M2), the disconnected-guard dialogs
  (Commit/Update → "connect first"), the Connect dialog open/cancel (M4), the Model Repositories and History Browser
  context menus (M4/M7), and the Developer perspective's diagnostics views (M10). Runs under `tycho-surefire`
  (`eclipse-test-plugin`, `useUIHarness`) against the launched product; needs a display (Xvfb on CI). The end-to-end
  tier (driving a spawned Local Vellum through the full loop) is the remaining test work.
- **Verified 2026-08-28 — the Tycho tier is not theoretical.** The `-Ptycho` build was run for the first time in
  this repository and came back green: **17/17 modules** (bundles, feature, both products) and **76 tests across
  39 classes, 0 failures** in the three test bundles, in ~3 minutes on an ordinary headless Linux container under
  `xvfb-run`. This note and `repository-rcp/README.md` had described the plan; nothing had executed it, and
  `repository-rcp/pom.xml` still called the tree "structurally complete scaffolding" whose lifecycle wiring was
  outstanding work — a claim the README already contradicted. Both are corrected. The invocation, its three
  requirements (JDK 21, reachable `download.eclipse.org`, a display) and the distinct way each one fails are in
  [`repository-rcp/README.md`](../../repository-rcp/README.md) under *Tycho build*.
- **Parent:** [vellum-rcp-application.md](vellum-rcp-application.md) (M0, M11)
- **Grounded in:** the reactor `pom.xml` (Java 17, surefire 3.2.5, `ci` profile with the CycloneDX SBOM plugin,
  reproducible-build discipline per [ADR 0001](../adr/0001-repository-module-split.md)),
  `repository-integration-tests` (the cross-tier suite + `TestRepoRoot` repo-shape helper).

Turn `repository-rcp` into a **cross-platform Eclipse product** and lock the whole app behind a **test matrix**
that runs in CI — reusing the reactor's existing conventions rather than inventing new ones.

---

## 1. Framing

The reactor is **plain Maven**; the RCP module is the only **Tycho/OSGi** one. M11:

- introduces **Tycho** packaging *only* on `repository-rcp` (and its p2 helper modules) — the six existing modules
  stay plain-Maven jars;
- **p2-wraps** `repository-client` + `repository-emf` (JDK/EMF-only) so the OSGi product can consume them;
- produces **per-OS/arch product archives** + a p2 update site;
- adds the **SWTBot UI** and **end-to-end** test tiers on top of the existing unit/integration suites;
- keeps the reactor's **reproducibility + SBOM** guarantees for the product.

## 2. Build topology

```mermaid
flowchart TD
  subgraph plain["plain Maven (jars)"]
    core["repository-core"]
    client["repository-client"]
    emf["repository-emf"]
    server["repository-server"]
  end
  subgraph tycho["Tycho / OSGi (repository-rcp)"]
    p2wrap["p2 wrap<br/>(client + emf → bundles)"]
    bundles["workbench bundles + feature"]
    prod["eclipse-repository<br/>(.product export)"]
  end
  client --> p2wrap
  emf --> p2wrap
  p2wrap --> target["target platform (.target)<br/>Eclipse release + EMF(.edit.ui) + SWTBot"]
  target --> bundles --> prod
  server -->|shaded dist — resource, not OSGi| prod
```

## 3. p2 wrapping (client + emf → bundles)

`repository-client` and `repository-emf` are clean, dependency-light modules, so make them **proper bundles**
rather than opaque wrapped jars:

```text
// on repository-client and repository-emf (build side):
add an OSGi MANIFEST.MF via bnd-maven-plugin           // Bundle-SymbolicName, Export-Package, no dirty deps
publish a p2 repository from the reactor jars           // Tycho / p2-maven-plugin
// repository-rcp's target platform references that p2 repo + the Eclipse release
```

- Manifest-first keeps them **usable as plain jars too** (the CLI/tests don't change) while gaining OSGi metadata.
- Pin the target platform (`.target`) to a specific Eclipse release for reproducible resolution.

## 4. Product composition

| Artifact | Tycho packaging | Contents |
|---|---|---|
| `com.vellum.workbench.feature` | `eclipse-feature` | the workbench bundles (app/ui/core/emf/dev) + Vellum + EMF deps |
| `com.vellum.workbench.product` | `.product` (feature-based) | product id, branding, splash, default perspective |
| `com.vellum.workbench.repository` | `eclipse-repository` | cross-platform archives + p2 update site |
| bundled server dist | product resource | shaded `repository-server` (+ deps) for M3's spawned local server — **not** OSGi-wired |

**Targets:** `win32.x86_64`, `linux.gtk.x86_64`, `macosx.cocoa.x86_64`, `macosx.cocoa.aarch64` (+ linux aarch64 as
needed); optional **bundled JRE** (a jlink runtime) so a first-time user needs no separate Java.

## 5. Test matrix

Every milestone's tests slot into one of four tiers; the first two already exist in the reactor.

| Tier | Runner | What (by milestone) |
|---|---|---|
| **Unit (headless)** | surefire | M2 registry/recorder, M3 controller state, M5 counts/`previewUpdate`, M6 `MergeSession`, M7 graph builder, M8 ACL invariants, M9 blob round-trip, M10 recorder. |
| **Integration (SDK ↔ server)** | surefire + spawned server (`repository-integration-tests` pattern) | share→checkout→commit→update→merge→history→ACL→blob against a real local server. |
| **SWTBot (UI)** | `tycho-surefire` (`eclipse-test-plugin`), headless display | ✅ landed: shell smoke (M0/M1), menu structure (M4/M5/M2), disconnected-guard dialogs (M5), Connect dialog (M4), Model Repositories + History Browser context menus (M4/M7), Developer views (M10). Server-driven cases (live commit/Merge Wizard, attach) fold into the end-to-end tier below. |
| **End-to-end (product)** | `tycho-surefire` UI test driving a spawned Local Vellum | the full loop through the real workbench. |

## 6. SWTBot UI harness

```text
com.vellum.workbench.tests  (eclipse-test-plugin)
  - runs the workbench in a test harness; SWTBot drives widgets
  - headless via a virtual display (Xvfb on Linux CI); native on dev machines
  - shares fixtures with integration tests (a spawned Local Vellum, sample .ecore)
```

- Each UI drill-down's matrix (e.g. M6 mixed/all-mine/all-theirs/cancel) becomes an SWTBot case here.
- Keep UI tests **coarse** (happy-path + key branches); push fine assertions down to the headless unit tier.

## 7. End-to-end suite

One product-level test proves the reference workflow end to end:

```mermaid
sequenceDiagram
  participant T as E2E test (SWTBot)
  participant WB as Workbench
  participant LS as Local Vellum (spawned)
  T->>WB: import sample .ecore, New Model, edit
  T->>WB: Share to Local Vellum
  WB->>LS: share
  T->>WB: second workspace checkout, edit, commit
  T->>WB: first commit stale, Update, resolve Merge Wizard
  T->>WB: open History Browser, Compare versions
  T-->>T: assert versions, merged state, history rows
```

## 8. CI pipeline (extends the `ci` profile)

```mermaid
flowchart LR
  A["mvn verify (reactor)<br/>unit + integration"] --> B["Tycho build<br/>bundles + product"]
  B --> C["SWTBot UI (Xvfb)<br/>+ end-to-end"]
  C --> D["CycloneDX SBOM<br/>(per module + product)"]
  D --> E["export archives per OS/arch<br/>+ p2 update site → CI artifacts"]
```

- The plain-Maven `verify` runs first (fast feedback); the Tycho product + UI tiers run after.
- SWTBot needs a display → **Xvfb** (Linux); mac/win product export can run on their own runners for signing.
- The existing repo-shape tests (`TestRepoRoot`, supply-chain) get a new-module check so `repository-rcp` doesn't
  break the reactor's invariants.

## 9. Reproducibility & provenance

- **Reproducible archives:** honor `project.build.outputTimestamp` / `SOURCE_DATE_EPOCH` and a **pinned target
  platform**, so a given commit yields byte-stable product archives.
- **SBOM:** the CycloneDX plugin (already in `ci`) emits an SBOM per module; extend it to the **product** so the
  shipped app carries a full bill of materials (Eclipse + EMF + Vellum + bundled JRE).
- **Signing (flagged, optional):** Windows Authenticode + macOS notarization on the respective runners; Linux
  archives unsigned. Deferred unless distribution requires it.

## 10. Deliverables

- `vellum-workbench-<version>-<os>.<arch>.zip|tar.gz` per platform (optionally with a bundled JRE).
- a **p2 update site** for in-app updates.
- an **SBOM** for the product.
- the bundled **Local Vellum** server distribution inside the product.

## 11. Risks & edge cases

| Risk | Mitigation |
|---|---|
| Mixing Tycho + plain Maven | Tycho packaging only on `repository-rcp`; consume the rest via the p2-wrapped jars. |
| Target-platform drift | pin the `.target` to a fixed Eclipse release + fixed Vellum p2 repo; update deliberately. |
| SWTBot flakiness | coarse UI tests, generous waits, retries on CI; heavy assertions in the headless tier. |
| Bundled-JRE size | offer both with-JRE and without-JRE archives. |
| Server dist coupling | ship it as a **resource** (classpath-launched child JVM), never an OSGi dependency (ADR 0001). |

## 12. Steps feeding M11

1. **p2 wrap** — bnd manifests on client + emf; publish the Vellum p2 repo; pin the `.target`.
2. **Product** — `.product` + feature + `eclipse-repository`; export one platform end to end.
3. **Bundle the server dist** (shaded `repository-server`) as a product resource for M3.
4. **SWTBot harness** (`eclipse-test-plugin`) + Xvfb; port each milestone's UI matrix.
5. **End-to-end** product test (share→commit→update→merge→history vs spawned server).
6. **CI + provenance** — extend the `ci` profile: Tycho + UI tiers, cross-platform export, product SBOM,
   reproducible timestamps, new-module repo-shape check.

Steps 1–3 unblock a runnable product; 4–6 lock quality and shipping. M11 depends on M0 (Tycho scaffolding) and the
milestones whose UI it tests, and is the reactor's first Tycho/OSGi footprint.
