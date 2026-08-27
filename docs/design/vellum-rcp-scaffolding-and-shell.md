# Vellum Workbench — Drill-down: Scaffolding & Shell (M0, M1)

- **Status:** **Spec draft, implemented since.** M0 and M1 shipped: the Tycho/OSGi scaffolding
  (`com.vellum.workbench.{target,feature,product}` + the bundle set) and the shell —
  `WorkbenchApplication`/`WorkbenchAdvisor`, `VellumActionBarAdvisor`, `VellumWorkbenchWindowAdvisor`,
  `ModelingPerspectiveFactory`, `ModelExplorerView` over `providers/WorkspaceContentProvider`, and
  `WorkbenchBootstrap`. The workspace model named here later moved out of the RCP tier entirely, into
  `repository-clientkit` (ADR 0004). Its **vocabulary is now reconciled** against the built code — see
  [Reconciled against the code](#reconciled-against-the-code) for the sketch-name → shipped-name map. The prose
  remains the pre-implementation design; where it and the code differ, the code is authoritative.
- **Parent:** [vellum-rcp-application.md](vellum-rcp-application.md) (§3, §4.1, §5, M0, M1)
- **Grounded in:** the client SDK workspace layer —
  `client/workspace/{Workspace,WorkspaceLocator,WorkspaceStore,ProjectSpaceHandle}`,
  `client/workspace/directory/DirectoryFacade` (+ `DirNode`/`NodeKind`), `client/ProjectSpace`; the reactor
  `pom.xml` (Java 17); packaging mechanics shared with
  [vellum-rcp-packaging-and-tests.md](vellum-rcp-packaging-and-tests.md) (M11).

The two foundation milestones. **M0** stands up the first Tycho/OSGi module so an *empty* product launches. **M1**
lays the **workbench shell** — advisors, the Modeling perspective, the workspace model, and the Model Explorer —
that every later milestone (M2–M10) plugs into. Nothing here touches the server or the wire.

---

## 1. Scope split

| | M0 · Scaffolding | M1 · Workbench shell |
|---|---|---|
| **Goal** | an empty product launches on the dev platform | a usable, persistent workbench with a live navigator |
| **Deliver** | reactor module, 5 bundle skeletons, `.target`, p2-wrap of client+emf, feature + `.product`, branding | advisors, Modeling perspective, workspace model over the SDK, Model Explorer, extension seams, persistence |
| **Server** | none | none |
| **Exit** | `New → Vellum Workbench` opens an empty branded window | import a local `.ecore`, see it in the navigator, restart and it is still there |

M0 is the subset of the M11 packaging story needed to *run*; M11 later adds cross-platform export, the test
matrix, and provenance. This drill-down does not re-specify Tycho — it references M11 and focuses on the module
skeleton and the shell.

## 2. M0 — bundle skeleton & wiring

Five OSGi bundles (parent §3), each with `MANIFEST.MF` + `build.properties`; `app` also carries `plugin.xml` and
the `.product`. Dependencies are **manifest-declared** (`Require-Bundle` / `Import-Package`), mirroring the Maven
layering.

```mermaid
flowchart TD
  subgraph vellum["Vellum bundles (Tycho eclipse-plugin)"]
    app["com.vellum.workbench.app<br/>product · advisors · perspectives · branding"]
    ui["com.vellum.workbench.ui<br/>views · editors · dialogs · wizards"]
    coreB["com.vellum.workbench.core<br/>workspace model · session mgr · local-server ctl (no SWT)"]
    dev["com.vellum.workbench.dev<br/>developer perspective · diagnostics"]
    emfui["com.vellum.workbench.emf<br/>reflective editor glue · onboarding"]
  end
  app --> ui --> coreB
  dev --> coreB
  emfui --> ui
  coreB --> clientB["repository-client (p2-wrapped bundle)"]
  emfui --> emfB["repository-emf (p2-wrapped) + org.eclipse.emf.edit.ui"]
  ui --> eclipseB["org.eclipse.ui · workbench · ui.views.properties"]
```

- **`core` stays SWT-free** so the workspace model, session manager, and local-server controller (M3) are
  headless-unit-testable and reusable outside the UI.
- `repository-client` / `repository-emf` arrive as **bundles** via the p2 wrap (M11 §3) — `core`/`emf` just
  `Require-Bundle` them.
- Version ranges are pinned against the `.target`, not floating.

## 3. M0 — target platform

A single pinned `.target` file drives reproducible resolution (M11 §3, §9):

```text
com.vellum.workbench.target  (.target file)
  - Eclipse release p2 repo         (fixed release URL + version)   // org.eclipse.ui, workbench, ...
  - EMF + EMF.Edit(.ui) p2 repo     (fixed EMF version)             // reflective editors, item providers
  - Vellum p2 repo                  (built from the reactor jars)   // repository-client, repository-emf
// every bundle resolves ONLY against this target — no floating "latest"
```

- Referenced by the parent reactor so `mvn verify` resolves the same set the IDE does.
- The Vellum p2 repo is produced by the M11 p2-wrap step; M0 consumes it.

## 4. M0 — product & branding

```text
com.vellum.workbench.product  (.product, feature-based → the M11 feature)
  id            = com.vellum.workbench.product
  application   = org.eclipse.ui.ide.workbench (or a custom application id)
  defaultPerspective = com.vellum.workbench.perspective.modeling   // M1 delivers it
  branding      : name "Vellum Workbench", splash, window icons, about text
  vmArgs/programArgs, -Dosgi.instance.area for the workspace location (§8)
```

```text
class WorkbenchApplication implements IApplication:              // com.vellum.workbench.app
    start(context):
        display = PlatformUI.createDisplay()
        code = PlatformUI.createAndRunWorkbench(display, new WorkbenchAdvisor())   // §5
        return code == RESTART ? EXIT_RESTART : EXIT_OK
```

- **M0 exit:** with a stub perspective (empty layout) the product launches and shows a branded, empty window. M1
  replaces the stub with the real Modeling perspective and its parts.

## 5. M1 — advisors

Three standard RCP advisors compose the shell; keep them thin — behavior lives in views/handlers.

```text
class WorkbenchAdvisor extends WorkbenchAdvisor:
    getInitialWindowPerspectiveId() = "…perspective.modeling"
    initialize(cfg): cfg.setSaveAndRestore(true)                  // persist window + editor state
    postStartup(): WorkspaceView.INSTANCE.restore()             // §6, §8 — reload servers + project handles

class WorkbenchWindowAdvisor extends WorkbenchWindowAdvisor:
    preWindowOpen(): show menu + status bar; set initial size/title "Vellum Workbench"
    createActionBarAdvisor(...) = new ActionBarAdvisor(...)

class ActionBarAdvisor extends ActionBarAdvisor:
    makeActions(): register retargetable commands (share, checkout, commit, update, …)  // handlers land per-milestone
    fillMenuBar/fillCoolBar(): File · Edit · Vellum · Window · Help
```

- Actions are **declared** here but their handlers are contributed by later milestones (M4/M5/M6…), so the shell
  never needs editing when a sync feature lands.

### 5.1 Familiar menus & toolbar (implemented)

The shell now presents the full set of actions through familiar chrome, all over the commands/handlers model:

- **The placement rule.** Menu placement follows one rule, so a new action's home is derived rather than argued:
  **File owns what crosses the *application* boundary (disk ↔ workspace); the Vellum menu owns what crosses the
  *repository* boundary (workspace ↔ server).** Import/Export a model and Register a metamodel read or write local
  files and never talk to a server, so they are File actions; Share/Checkout/Commit/Update are Vellum actions. The one
  judgement call is a **sample loader** (Load Example), which is a demo affordance rather than a document operation the
  user performs on a file of their own — it stays on Vellum. `WorkbenchMenusTest` asserts both halves of the rule; it
  exists because the rule and the contributions had previously drifted apart.
- **Standard menus** (`VellumActionBarAdvisor`, `ActionFactory`): **File** (Save, **Import / Export Model**, Register
  Metamodel — contributed here by the emf bundle, Exit), **Edit** (Undo/Redo), **Window** (Show View, Open
  Perspective, **Preferences**), **Help** (**About** — the product's `aboutText`). File declares **named** group
  markers (`new`, `io`, `metamodel`) alongside the conventional `additions`, and contributions target the named ones —
  `additions` leaves ordering at the mercy of bundle load order, a named group pins it. `additions` is kept as the last
  anchor because generated EMF editors and other third parties insert there by convention. **Export Model**
  (`ExportModelHandler`) is the inverse of Import: it serializes the selected project's model back to a standard `.xmi`
  via the shared `EmfModelMapper`.
- **Vellum menu** (unchanged id/groups) carries the domain actions: server (Start/Stop, Connect/Disconnect), share
  (Share/Checkout/Delete), sync (Commit/Update + the **Real-time Updates** toggle), history (Compare), admin
  (**Manage Local Data…**, the sample loader). The `admin` group is where the rule's *third* case lands: an action that
  administers the workspace rather than moving a document across either boundary. **Manage Local Data** (ADR 0016)
  opens `ManageLocalDataView` and is deliberately **not** gated on a connection — local storage is what a user manages
  when the server is unreachable, so a session requirement would withhold the screen exactly when it is wanted.
- **No inherited tooling menus — and where they actually come from.** `org.eclipse.search` and `org.eclipse.debug.ui`
  declare `org.eclipse.ui.actionSets` with `visible="true"`, so they mint top-level **Search** and **Run** menus in
  *any* RCP app whose runtime resolves them, regardless of what `fillMenuBar` builds. **The shipped product does not
  resolve them.** It includes `org.eclipse.rcp`, not `org.eclipse.platform`; the assembled linux product was inspected
  and carries 142 bundles with no `org.eclipse.search`, `org.eclipse.debug.ui` or `org.eclipse.ui.externaltools`. So a
  Run/Search menu seen while developing is a **launch-configuration** symptom, not a product one — most often a PDE
  launch that runs against the whole target platform (which pulls `org.eclipse.platform.feature.group`) instead of the
  product's own plugin set, e.g. *Run As ▸ Eclipse Application* with default settings. Fix it there: launch the
  product, or deselect those bundles.
  An `org.eclipse.ui.activities` block in `com.vellum.workbench.app` binds the bundles to an activity that is never
  enabled, and the workbench filters every contribution bound to a disabled activity, action sets included. It is a
  **defensive guard for exactly those wider-runtime configurations**, and it keeps holding if the product or target is
  ever widened — but measured against the product it is inert: disabling it and re-running the UI tests changes
  nothing. `WorkbenchMenusTest` asserts the outcome (no such menus in the bar), which the narrow feature list already
  satisfies; it is a regression guard, not proof the filter bites. It filters *presentation* only — removing bundles
  from the runtime is the target platform's job.
- **Main toolbar** (`toolbar:org.eclipse.ui.main.toolbar`, the coolbar already enabled): grouped buttons for the
  daily drivers — server start/stop, connect/disconnect, commit/update/compare, the realtime toggle, share/checkout
  — with a generated flat **icon set** (`icons/`, wired via `org.eclipse.ui.commandImages`).
- **Preferences** (`org.eclipse.ui.preferencePages` → `VellumPreferencePage` over a `ScopedPreferenceStore`): the
  default server connection (host/port/TLS/user) the **Connect dialog prefills and writes back**, seeded by
  `VellumPreferenceInitializer` (localhost:8080 / admin, matching the bundled Local Vellum).
- **Real-time toggle** (`toggleRealtime`, a toggle-state command): flips `AutoUpdateService` on/off and persists the
  choice (`VellumPreferences.REALTIME_ENABLED`); `postStartup` applies the persisted value and reconciles the
  toggle's visible state.
- **Connection-aware enablement** (`WorkbenchSessionSourceProvider`): a source provider publishes the
  `com.vellum.workbench.connected` core-expression variable (tracked off the session, re-fired on the UI thread), and
  `org.eclipse.core.expressions.definitions` (`isConnected` / `isDisconnected`) drive `enabledWhen` on the handlers —
  Connect enables only when disconnected; Disconnect enables only when connected — so the buttons **grey out** instead
  of popping a "connect first" dialog. **Selection-aware** gates compose on top via built-in `selection` expression
  definitions (`workspaceProjectSelected` / `remoteProjectSelected` / `historyVersionSelected`, each an
  `<iterate>`+`<instanceof>` over the active selection): Commit / Update / Share enable only with a connection **and** a
  workspace project selected; Checkout / Checkout Branch / Delete only with a connection and a Model Repositories row;
  Compare / Open Version only with a connection and a History Browser row; Export Model (no connection) only with a
  workspace project. The runtime guards remain as a safety net.

## 6. M1 — workspace model over the SDK

The RCP model is a **thin projection** over the existing SDK workspace layer — it adds UI state (selection,
dirty, decoration) and events, not a second source of truth.

```mermaid
classDiagram
  class WorkspaceView {
    +servers: ServerInfo[*]
    +projects: ProjectSpaceView[*]
    +restore() void
    +persist() void
    +addListener(WorkspaceListener) void
  }
  class ProjectSpaceView {
    +handle: ProjectSpaceHandle
    +state: LOCAL | SHARED | CHECKED_OUT
    +projectSpace: ProjectSpace
    +dir: DirectoryFacade
    +dirty: bool
  }
  class SdkWorkspace {
    +projectSpaces(): ProjectSpaceHandle[*]
    +servers(): ServerInfo[*]
    +open(handle): ProjectSpace
  }
  WorkspaceView --> SdkWorkspace : wraps client/workspace/Workspace
  WorkspaceView o-- ProjectSpaceView
  ProjectSpaceView --> DirectoryFacade : list/tree(path) → DirNode
  ProjectSpaceView --> ProjectSpace
```

```text
// com.vellum.workbench.core — no SWT
class WorkspaceView:                                            // singleton, event source
    locator = WorkspaceLocator.atRoot(instanceArea())           // Eclipse -Dosgi.instance.area (§8)
    restore():
        sdk = locator.locate()                                   // WorkspaceStore.load() — existing SPI
        for h in sdk.projectSpaces(): projects += ProjectSpaceView(h, open lazily)
        servers = sdk.servers(); fire(WORKSPACE_LOADED)
    persist(): locator.persist(toSdkWorkspace())                 // WorkspaceStore.persist()
    open(node): node.projectSpace ??= locator.open(node.handle)  // lazy; installs recorder (M2) on first open
```

- **Reuses the SDK's `WorkspaceStore` persistence SPI** and `WorkspaceLocator` (already present) — the RCP layer
  adds no new on-disk format, only the Eclipse instance-area location and change events for the views.
- `ProjectSpaceView.state` maps 1:1 to `ProjectSpaceHandle` origin (LOCAL / SHARED / CHECKED_OUT), the same states M4
  transitions.

## 7. M1 — Model Explorer

A lazy `TreeViewer` over `DirectoryFacade`; the one navigator every milestone contributes context actions to.

```text
class ModelExplorerView extends ViewPart:                        // com.vellum.workbench.ui
    contentProvider:
        roots()          = WorkspaceView.projects
        children(node)   = node is ProjectSpaceView ? dir.list("/")        // DirNode[*]
                         : node is DirNode(FOLDER) ? dir.list(node.path)
                         : []                                          // MODEL/FILE are leaves
    labelProvider:  icon by NodeKind (FOLDER/MODEL/FILE) + project state
    decorator:      dirty badge (uncommitted), state badge (LOCAL/SHARED/CHECKED_OUT), not-yet-uploaded (M9)
    selection → Properties view; double-click MODEL → open reflective editor (M2)
    context menu = a declared menu contribution filled by later milestones (share/checkout/commit/…)
    refresh on WorkspaceView events (WORKSPACE_LOADED, node dirty, structure change)
```

- **Content pulls straight from `DirectoryFacade.list/tree`** (`DirNode{id,name,kind,path}`) — no shadow tree.
- The context menu is a **stable extension surface**: M4 adds Share/Checkout, M5 Commit/Update, M8 Permissions,
  M9 Attach — none of them edit the view.
- **The context menu is scoped to the selected node kind.** Every contribution to
  `popup:com.vellum.workbench.ui.modelExplorer` carries a `visibleWhen`, so a project, a folder, a model and a file
  each offer only the actions that could apply to them — rather than one flat menu of everything with most entries
  greyed out. The gating definitions are `projectNodeSelected`, `folderNodeSelected`, `modelNodeSelected`,
  `fileNodeSelected`, `structureNodeSelected` (any node inside a project), `containerNodeSelected` (a project root or
  folder — anything you can create a child in) and `versionedElementSelected` (a model or file, which have their own
  history).
- **`visibleWhen` is structural; `enabledWhen` is transient.** Visibility answers *"could this ever apply to this
  object?"* and is decided by node kind alone. Enablement answers *"is it possible right now?"* and keeps the
  conditions that come and go — notably `isConnected`. The split is deliberate: hiding actions while offline would
  make the menu change shape as the connection flaps, which is worse than a disabled entry. So **Commit stays
  visible-but-disabled** on a disconnected project, while **Delete Folder is simply absent** from a model.
  `ContextMenuScopingLiveTest` pins all three menus in the running workbench; `DeleteActionEnablementLiveTest` covers
  the enablement half.

## 8. M1 — persistence & lifecycle

```mermaid
sequenceDiagram
  participant P as Platform
  participant WA as WorkbenchAdvisor
  participant WM as WorkspaceView
  participant L as WorkspaceLocator
  participant ST as WorkspaceStore (SDK SPI)
  participant NAV as Model Explorer
  P->>WA: postStartup
  WA->>WM: restore()
  WM->>L: locate()
  L->>ST: load()
  ST-->>WM: servers + project handles
  WM-->>NAV: WORKSPACE_LOADED → populate tree
  Note over WM: project spaces opened lazily on first expand/open
  P->>WA: preShutdown
  WA->>WM: persist()
  WM->>L: persist(workspace)
  L->>ST: persist() + checkpoint open spaces
```

- **Location:** the Eclipse **instance area** (`-Dosgi.instance.area`) is the workspace root; `WorkspaceLocator`
  writes per-project state dirs under it (`WorkspaceStore.projectDir`), so uncommitted work survives restart.
- **Save/restore:** `setSaveAndRestore(true)` keeps open editors/perspective; `WorkspaceView.persist()` keeps the
  Vellum-side handles, sessions, and pending change packages.
- **Offline-first:** none of this needs a server — a first-time user can model locally, quit, and resume before
  ever sharing.

## 9. M1 — extension seams (so later milestones don't touch the shell)

| Seam | Mechanism | Filled by |
|---|---|---|
| Navigator actions | declared context-menu contribution on the Model Explorer | M4/M5/M8/M9 |
| Auxiliary custom views | `com.vellum.workbench.customView` extension point (parent §10, §12) | M10 + contributed views |
| Editors | editor extension keyed by model type; default reflective editor | M2 |
| Perspectives | `org.eclipse.ui.perspectives` | M1 (Modeling), M10 (Developer) |
| Commands/handlers | retargetable commands declared in the shell, handlers per feature | M4–M9 |

Designing these seams in M1 is what keeps every later milestone **additive**.

## 10. Edge cases

| Case | Handling |
|---|---|
| First launch, empty instance area | `WorkspaceStore.load()` returns an empty `Workspace`; navigator shows an empty-state hint. |
| Corrupt/partial workspace state | load skips unreadable handles with a logged warning; the rest restore. |
| Project space referenced but data missing | node shows an error decoration; offer Remove (detach) — no crash. |
| Metamodel for a stored model absent | node lists but the editor prompts *Import Ecore* (M2 handoff) on open. |
| Two windows | single `WorkspaceView` (per instance area); views share it; Eclipse already single-instances the area. |

## 11. Testing (M0, M1)

- **M0 (smoke):** the product launches headlessly to the empty perspective; the `.target` resolves with no
  floating versions; bundles satisfy their `Require-Bundle` against the target.
- **M1 headless (unit):** `WorkspaceView.restore/persist` round-trips servers + handles via a fake
  `WorkspaceStore`; lazy `open()` opens a `ProjectSpace` once; events fire on load/dirty. (SWT-free `core`.)
- **M1 UI (SWTBot, M11 tier):** import a local `.ecore` → node appears; expand folders (lazy content) → models;
  select → Properties populates; restart → tree restored.

## 12. Steps feeding M0 & M1

**M0**
1. **Reactor module** `repository-rcp` (Tycho) + the pinned **`.target`** (Eclipse + EMF + Vellum p2 from M11 §3).
2. **Bundle skeletons** — five `MANIFEST.MF`/`build.properties`; manifest-declared dependency wiring.
3. **Product + branding** — `.product`, `WorkbenchApplication`, splash/icons; **stub perspective** so it launches.

**M1**
4. **Advisors** — `WorkbenchAdvisor`/`WindowAdvisor`/`ActionBarAdvisor`; declare retargetable commands.
5. **Modeling perspective** (`IPerspectiveFactory`) — navigator left, editor area top-right, auxiliary bottom-right
   (parent §4.1), with placeholders for later views.
6. **Workspace model** over the SDK (`core`, SWT-free) + **persistence** via `WorkspaceLocator`/`WorkspaceStore`
   at the instance area; headless tests.
7. **Model Explorer** — lazy tree over `DirectoryFacade`, decorations, selection→Properties, empty context menu.
8. **Extension seams** — customView point, editor/handler/command declarations — then the SWTBot smoke test.

Steps 1–3 give a launchable empty product (M0 exit); 4–8 give a persistent, navigable shell (M1 exit) that M2
(onboarding) and M3 (local server) build on directly. M0/M1 are the head of the critical path
(M0 → M1 → M3 → M4 → M5 → M6 → M11) and introduce no server or wire change.


## Reconciled against the code

The Status line above records that this note is the **pre-implementation spec** and that the code is
authoritative where the two differ. This section is that reconciliation, done the cheap and durable way: rather
than rewrite a design document into a description of its own outcome, it maps the **sketch vocabulary below to
the built vocabulary**, so a reader who greps a name from this note lands on the type that actually exists.
Everything not listed was checked and matches.

| In this note | Built as |
|---|---|
| `WindowAdvisor` | `VellumWorkbenchWindowAdvisor` |
| `ActionBarAdvisor` | `VellumActionBarAdvisor` |
| the workspace model over the SDK | moved out of the RCP tier entirely to `repository-clientkit` (ADR 0004) |

Verified unchanged: `WorkbenchAdvisor`, `ModelingPerspectiveFactory`, `ModelExplorerView`, `WorkbenchBootstrap`,
`VellumPreferences.REALTIME_ENABLED`, and the Tycho `target`/`feature`/`product` projects.
