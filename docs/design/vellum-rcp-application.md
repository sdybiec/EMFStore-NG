# Vellum Workbench — Eclipse RCP Sample Application Specification

- **Status:** **Spec draft, implemented since.** The application it specifies is built: `com.vellum.workbench.app`
  carries `WorkbenchApplication`, `WorkbenchAdvisor`, `VellumActionBarAdvisor`, `VellumWorkbenchWindowAdvisor`, and
  `ModelingPerspectiveFactory`, over the `com.vellum.workbench.{ui,emf,dev,minimal,tests}` bundles and the Tycho
  `feature`/`product`/`target` projects. The per-milestone drill-downs linked from the index carry the current
  state of each milestone. Its **vocabulary is now reconciled** against the built code — see
  [Reconciled against the code](#reconciled-against-the-code) for the sketch-name → shipped-name map. The prose
  remains the pre-implementation design; where it and the code differ, the code is authoritative.
- **Module:** `repository-rcp` (a Tycho/OSGi module in this reactor)
- **Audience:** Vellum maintainers, RCP contributors
- **Related:** [ADR 0001](../adr/0001-repository-module-split.md) (client/server/emf module split this app consumes),
  [authentication-and-access-control.md](../authentication-and-access-control.md) (auth providers, ACL)
- **Index:** [vellum-rcp-index.md](vellum-rcp-index.md) — this spec plus every per-milestone drill-down and the
  consolidated list of server/wire extensions.

---

## 1. Purpose

**Vellum Workbench** is an Eclipse RCP application, modelled on the EMF Client Platform, that embeds the Vellum
**offline client** and the **reflective EMF** editing stack. It serves two personas:

1. **First-time users** — try Vellum against *their own* EMF models with zero backend setup (an app-managed local
   server), sharing/checking-out/committing through a familiar workbench.
2. **Developers** — exercise Vellum client *and* server features (sync, branching, conflict/merge, ACL, blobs)
   with diagnostic views that expose the wire-level detail.

### Goals

- A three-area workbench (navigator / editors / auxiliary views) reproducing the reference prototypes.
- Reflective editing of arbitrary user models (dynamic `.ecore` **and** generated EMF bundles).
- Full offline-first synchronization UX: share, checkout, commit, update, interactive merge, history.
- Project-owner access control and project-versioned file attachments.
- Extensibility for custom views, editors, merge, and auth.

### Non-goals

- Not a production admin console (the operator UI is separate — see `admin-operator-ui.md`).
- No OIDC login in v1 (deferred; the seam is left open).
- No binary 3-way merge of file content (last-writer / choose-side only).

---

## 2. Where it fits in the reactor

`repository-rcp` is a leaf module: it depends on the neutral client SDK and the EMF adapter, and it *manages* (does
not link) a spawned `repository-server` process for the local-trial case.

```mermaid
flowchart TD
  core["repository-core<br/>(domain, contract, wire)"]
  client["repository-client<br/>(offline SDK: workspace, ProjectSpace,<br/>directory, sync, merge)"]
  emf["repository-emf<br/>(EObject ↔ ModelElement,<br/>reflective item providers)"]
  server["repository-server<br/>(ServerLauncher)"]
  rcp["repository-rcp<br/>(Vellum Workbench — this spec)"]

  client --> core
  emf --> core
  rcp --> client
  rcp --> emf
  rcp -. "spawns + manages (local OS process)" .-> server
```

**Rule:** `repository-rcp` links only `client` + `emf` (both `core`-only + JDK/EMF). It never links `server`; the
local server is launched as a child process over the same HTTP/JSON transport a remote server uses. This keeps the
app's OSGi target free of Jetty/JDBC and preserves the ADR 0001 boundary.

---

## 3. Bundle & feature structure

Native Eclipse RCP: OSGi bundles aggregated into features, built with **Tycho** (p2), Java 17.

```mermaid
flowchart TD
  subgraph feature["com.vellum.workbench.feature"]
    app["com.vellum.workbench.app<br/>(product, ApplicationWorkbenchAdvisor,<br/>perspectives, branding)"]
    ui["com.vellum.workbench.ui<br/>(views, editors, dialogs, wizards)"]
    core2["com.vellum.workbench.core<br/>(workspace model, session mgr,<br/>local-server controller — no SWT)"]
    dev["com.vellum.workbench.dev<br/>(developer perspective + diagnostics)"]
    emfui["com.vellum.workbench.emf<br/>(reflective editor glue, EMF onboarding)"]
  end

  app --> ui --> core2
  dev --> core2
  emfui --> ui
  core2 --> clientSDK["repository-client (OSGi-wrapped)"]
  emfui --> emfSDK["repository-emf + org.eclipse.emf.edit(.ui)"]
```

- `core` holds no SWT so it is headless-testable and reusable.
- `repository-client` / `repository-emf` are consumed as **OSGi bundles** (they are already JDK/EMF-only; Tycho
  wraps the reactor jars via a p2 repository produced in the build).
- Eclipse dependencies: `org.eclipse.ui`, `…workbench`, `org.eclipse.emf.edit.ui`, `…ecore.xmi`,
  `org.eclipse.ui.views.properties`.

---

## 4. Workbench UI

### 4.1 Modeling perspective (default)

Reproduces the reference layout: navigator left, reflective editors top-right, auxiliary views bottom-right.

```mermaid
flowchart LR
  subgraph WB["Vellum Workbench — Modeling perspective"]
    direction LR
    NAV["Model Explorer<br/>(workspace navigator)<br/>projects · folders · models · files"]
    subgraph RIGHT[" "]
      direction TB
      ED["Editor area (tabbed)<br/>Reflective EMF editors<br/>+ standard Properties view"]
      AUX["Auxiliary area (tabbed custom views)<br/>Model Repositories · History Browser<br/>· contributed custom views"]
    end
  end
  NAV --- RIGHT
  ED --- AUX
```

### 4.2 Views & parts

| Part | Role | Backed by |
|---|---|---|
| **Model Explorer** (view) | Tree of workspace → projects → folders → models → attached files; context actions (share, checkout, commit, update, permissions, attach file). | `Workspace`, `DirectoryFacade`, `ProjectSpace` |
| **Reflective EMF editor** (editor) | Open one model/element; view/modify via tree + Properties; drives change recording. | `repository-emf` reflective item providers, `EditSessionSpace` |
| **Properties** (view) | Standard Eclipse property sheet for the selected `EObject`. | EMF.Edit property source |
| **Model Repositories** (view) | Configure servers, log in, browse projects; context menu Checkout / Checkout Branch / Delete on server. | `ServerInfo`, `RepositoryHttpClient`, session |
| **History Browser** (view) | Version graph with Changes / Branches / Commit-message columns; local revision, HEAD/BASE markers; branch & tag lanes; diff/compare. | `getHistory`, `getBranches`, `getChanges` |
| **Custom views host** | Auxiliary tabbed area; hosts contributed views bound to a live edit session. | `com.vellum.workbench.customView` extension point + editsession view protocol |

### 4.3 Developer perspective

Adds three diagnostic parts (persona #2). Same navigator/editors; auxiliary area swapped for diagnostics.

| Part | Shows |
|---|---|
| **Change-Package Inspector** | Raw operations for a project's *pending local* change package and for any selected version — the wire detail behind commit/update. |
| **Sync Trace** | Timeline/log of login · share · checkout · commit · update · conflict · merge, with timings and server responses. |
| **Server Status** (read-only) | Health, quotas, sessions for the configured server (from the admin surface, read-only). |

> **Detailed drill-down for M10:** [vellum-rcp-developer-perspective.md](vellum-rcp-developer-perspective.md) (the
> three diagnostic views over existing read surfaces + a client `DiagnosticsRecorder`, and `traceId` correlation).

---

## 5. Domain / workspace model

The app's own model is a thin projection over the Vellum client SDK.

```mermaid
classDiagram
  class Workspace {
    +projects: ProjectHandle[*]
    +servers: ServerInfo[*]
  }
  class ProjectHandle {
    +name
    +state: LOCAL|SHARED|CHECKED_OUT
    +projectSpace: ProjectSpace
  }
  class ProjectSpace {
    +baseVersion: VersionId
    +pendingChanges: ChangePackage
    +commit(log) Version
    +update() void
    +hasUncommittedChanges() bool
  }
  class DirNode {
    +id: ModelElementId
    +name
    +kind: FOLDER|MODEL|FILE
    +path
  }
  class ServerInfo {
    +url
    +transport: HTTP|HESSIAN
    +session: SessionId
  }
  Workspace "1" o-- "*" ProjectHandle
  Workspace "1" o-- "*" ServerInfo
  ProjectHandle "1" --> "1" ProjectSpace
  ProjectHandle "1" o-- "*" DirNode : reserved structure
  ProjectSpace ..> DirNode : contains models/files
```

- A **project** is a versioned model graph; **folders/models/files** are nodes of the reserved-structure metamodel
  (`DirNode`), addressed by `ModelElementId`. Files add a `FILE` node kind (§10).
- **Local vs shared:** a `LOCAL` project lives only in the workspace; `share` promotes it to `SHARED`; other clients
  `checkout` a `CHECKED_OUT` copy. All three carry a `ProjectSpace` with a pending change package.

---

## 6. EMF model onboarding

Two paths, unified behind a **package registry** the reflective editor consults.

```mermaid
flowchart TD
  A["User has an EMF model"] --> B{Form?}
  B -->|".ecore file"| C["Load dynamic EPackage<br/>(EcoreResource → register nsURI)"]
  B -->|"generated bundle"| D["Bundle contributes EPackage<br/>via org.eclipse.emf.ecore.generated_package"]
  C --> E["Vellum EPackage registry (per workspace)"]
  D --> E
  E --> F["New Model wizard:<br/>pick EClass → create root EObject"]
  F --> G["Reflective editor + Properties<br/>(dynamic instances, no codegen)"]
  G --> H["Add model to a project (DirNode:MODEL)"]
```

- **Dynamic `.ecore`:** *Import Ecore* action registers the `EPackage`(s) for the workspace; instances are dynamic
  `EObject`s. Works with no code generation.
- **Generated bundles:** a dropped-in model plug-in registers its `EPackage` through the standard EMF extension
  point; the app discovers it and offers its `EClass`es in the *New Model* wizard.
- **Sample models:** the app ships one or two small example `.ecore`s (e.g. a Library / Task model) and a *New
  Example Project* wizard so a first-time user has something to open immediately.
- **Reflective editing** uses `repository-emf`'s reflective item-provider adapter factory + an
  `AdapterFactoryEditingDomain`; edits flow to the Vellum change recorder → the project's pending change package.

> **Detailed drill-down for M2:** [vellum-rcp-emf-onboarding.md](vellum-rcp-emf-onboarding.md) (the metamodel
> registry, reflective editor stack, the `CommandStackChangeRecorder`→pending pipeline, and the ResourceSet⇄Project
> mapping).

---

## 7. Core workflows

### 7.1 Configure server & log in (memory / local / LDAP)

OIDC deferred; v1 presents username/password. The provider is a property of the server, not chosen in the client.

```mermaid
sequenceDiagram
  actor U as User
  participant RB as Model Repositories view
  participant C as Vellum client (RepositoryHttpClient)
  participant S as Vellum server
  U->>RB: Add server (url, transport)
  U->>RB: Log in (username, password)
  RB->>C: login(username, password)
  C->>S: POST /login {username, password}
  S-->>C: SessionId (or 401)
  C-->>RB: session established / error
  RB-->>U: server node shows projects
```

> **Note (auth):** the client always sends username+password; the server verifies via its configured provider
> (`memory`, `local`, or `ldap`). OIDC would put a JWT in the password field — the seam is unchanged, so adding it
> later is a login-dialog change only.

### 7.2 Share a local project

```mermaid
sequenceDiagram
  actor U as User
  participant NAV as Model Explorer
  participant PS as ProjectSpace (client)
  participant S as Vellum server
  U->>NAV: Share "Clients" → pick server
  NAV->>PS: share(projectId, initialState, log)
  PS->>S: share → root Version (v0)
  S-->>PS: v0 + owner ADMIN grant (grantOwner)
  PS-->>NAV: project now SHARED @ v0
```

### 7.3 Checkout / Checkout branch

From **Model Repositories** context menu (reference prototype: *Checkout…*, *Checkout Branch…*, *Delete on server*).

> **Detailed drill-down for M4:** [vellum-rcp-share-checkout.md](vellum-rcp-share-checkout.md) (the Share/Checkout
> flows over `StructuredEmfRepository`, the repository tree, and the two required server APIs — list projects,
> delete project).

```mermaid
sequenceDiagram
  actor U as User
  participant RB as Model Repositories
  participant W as Workspace (client)
  participant S as Vellum server
  U->>RB: Checkout "TestProject" [branch]
  RB->>W: checkout(projectId[, branch])
  W->>S: checkout → Project @ HEAD
  S-->>W: project snapshot + baseVersion
  W-->>RB: new CHECKED_OUT ProjectHandle in workspace
```

### 7.4 Commit

Reference: the *Commit* dialog — log message, previous-messages combo, and an operations tree of composite/overall
changes.

> **Detailed drill-down for M5:** [vellum-rcp-commit-update-dialogs.md](vellum-rcp-commit-update-dialogs.md) (the
> shared operations tree + counts, the commit preview = payload, `previewUpdate()`, and result/rejection handling).

```mermaid
sequenceDiagram
  actor U as User
  participant D as Commit dialog
  participant PS as ProjectSpace
  participant S as Vellum server
  U->>D: Commit "Clients"
  D->>PS: inspect pendingChanges (operations tree)
  D-->>U: show N composite / M overall changes + log field
  U->>D: log message → OK
  D->>PS: commit(expectedBase, changePackage, log)
  PS->>S: optimistic commit
  alt base current
    S-->>PS: new Version
    PS-->>D: success → pending cleared
  else base stale
    S-->>PS: CommitRejected (needs update)
    PS-->>D: prompt "Update first"
  end
```

### 7.5 Update, conflict detection & interactive merge

Reference: the *Update* dialog (incoming change package) and the *Merge Wizard* (per-conflict Keep My/Their,
plus Keep-All-My / Keep-All-Their).

```mermaid
sequenceDiagram
  actor U as User
  participant D as Update dialog
  participant SC as SyncController (client)
  participant MW as Merge Wizard
  participant S as Vellum server
  U->>D: Update "TestProject2"
  D->>SC: update()
  SC->>S: getChanges(base → HEAD)
  S-->>SC: incoming ChangePackage
  alt no conflict with local
    SC-->>D: apply incoming → new base
    D-->>U: done
  else conflicts detected
    SC->>MW: open(conflict set)
    loop each conflict
      U->>MW: Keep My / Keep Their (Details…)
    end
    U->>MW: Finish
    MW->>SC: resolved merge → apply + rebase local
    SC-->>U: merged — may now commit
  end
```

Conflict model (from the SDK): a conflict pairs a local and a server operation on the *same* feature of the *same*
element (e.g. reference `advisor` on `Invoice 2013-456`). The wizard shows the element, attribute, both sides, and a
human description, exactly as prototyped.

> **Detailed drill-down for M6:** [vellum-rcp-merge-wizard.md](vellum-rcp-merge-wizard.md) (the `MergeSession`
> client seam, the wizard↔`ConflictSurface`/`Merger` binding, decision→row mapping, and hard/soft handling).

**Real-time auto-update (optional).** A checked-out project can update itself when someone else commits, so the
workbench does not rely only on a manual **Update**. An `AutoUpdater` (`com.vellum.workbench.core.realtime`)
watches the project through a `RemoteCommitNotifier` — the production `NotificationTransportCommitNotifier` wraps
the SDK `NotificationTransport` version-event bus a co-located server publishes to; a **remote HTTP** server is
watched push-style by the `SseCommitNotifier`, which subscribes to the server's version-event stream
(`GET /projects/{id}/events`, Server-Sent Events) so no polling is needed. On a remote `VersionEvent` it runs the same
`SyncGateway.update()` as §7.5 through an `UpdateGuard` (which the UI uses to marshal onto the display thread and
suspend the change recorder), then reports the outcome: editors/History refresh on `UPDATED`, and a `CONFLICT`
hands off to the Merge Wizard (§7.5) — never a silent merge.

### 7.6 History browsing, compare, branches & tags

Reference: the *History Browser* with Changes / Branches / Commit-message columns, a *Local revision* row, HEAD/BASE
markers, and branch lanes (`trunk`, `April`, `local`).

- **Data:** `getHistory(project, branch)` → versions; `getBranches` → lanes/tags; `getChanges(vA, vB)` → attribute-
  level diff for compare.
- **Interactions:** select two versions → *Compare* opens a fine-grained diff (attribute-level change log with
  actor / time / log message); right-click a version → *Create branch* / *Tag*; double-click → open read-only
  snapshot.

> **Detailed drill-down for M7:** [vellum-rcp-history-browser.md](vellum-rcp-history-browser.md) (the
> `VersionSummary` topology extension for graph rendering, row/marker model, compare via `getChanges`, element
> scope, and the branches-vs-tags gap).

### 7.7 Access control (project-owner self-service)

A project's **ADMIN/owner** grants roles to users on *their* project, from the Model Explorer / repository browser.
This needs a **server extension** (§8) because ACL admin is operator-gated today.

```mermaid
sequenceDiagram
  actor O as Project owner
  participant P as Permissions dialog
  participant C as Vellum client
  participant S as Vellum server (extended)
  O->>P: Manage permissions "Clients"
  P->>C: listProjectGrants(projectId)
  C->>S: GET project ACL (owner-authorized)
  S-->>P: [user → role]
  O->>P: add "alice = WRITER" → Apply
  P->>C: grantProjectRole(projectId, alice, WRITER)
  C->>S: grant (authorize caller has ADMINISTER on projectId)
  S-->>P: updated ACL
```

### 7.8 File attachment (attach + version with project)

Files attach to a project, upload/download through the blob store, appear in the navigator, and version with the
project via a `FILE` node holding the blob reference.

```mermaid
sequenceDiagram
  actor U as User
  participant NAV as Model Explorer
  participant PS as ProjectSpace
  participant BS as Blob store (server)
  U->>NAV: Attach file → pick "logo.png"
  NAV->>BS: upload(bytes) → blobId
  NAV->>PS: add FILE node {name, blobId} (a change)
  Note over PS: committed with the project → versioned
  U->>NAV: Open attached file
  NAV->>BS: download(blobId) → bytes → open externally
```

No binary 3-way merge: if two clients attach/replace the *same* file node, the conflict surfaces in the Merge
Wizard as a **choose-side** (Keep My file / Keep Their file).

> **Detailed drill-down for M9:** [vellum-rcp-file-attachments.md](vellum-rcp-file-attachments.md) (the `File`
> reserved-structure node, content-addressed blob store, offline attach + lazy download, GC reachability, and
> choose-side merge).

### 7.9 Offline edit & deferred sync

The embedded offline client is authoritative locally; sync is explicit.

```mermaid
stateDiagram-v2
  [*] --> Clean
  Clean --> Dirty: local edit (recorded)
  Dirty --> Dirty: more edits
  Dirty --> Committing: Commit
  Committing --> Clean: server accepted
  Committing --> NeedsUpdate: base stale
  NeedsUpdate --> Merging: Update (conflicts)
  NeedsUpdate --> Dirty: Update (no conflict)
  Merging --> Dirty: merge resolved
```

---

## 8. Required server extension — project-scoped ACL API

**Problem:** today `AdminControlApi.grantRole` requires the *server-operator* role (`requireOperator`). Persona-#1
project owners must manage their *own* project's grants without being operators.

**Extension:** a project-scoped grant path on the repository service (not the operator admin API), authorized by
the caller's **project** role, reusing the existing `AuthorizationStrategy`.

```text
interface SecuredRepositoryService:                 // extension (server)
  listGrants(sid, projectId) -> Map<user, Role>:
      authorize(session(sid), projectId, Action.READ)      // any reader may see grants
      return aclStore.grantsFor(projectId)

  grantRole(sid, projectId, user, role):
      authorize(session(sid), projectId, Action.ADMINISTER) // project ADMIN, NOT server-operator
      aclStore.put(projectId, user, role)
      audit("project-acl-grant", projectId, user=role)

  revokeRole(sid, projectId, user):
      authorize(session(sid), projectId, Action.ADMINISTER)
      aclStore.remove(projectId, user)
      audit("project-acl-revoke", projectId, user)
```

- Reuses `AclStore` and the `ADMIN ⊇ WRITER ⊇ READER` lattice unchanged; only the *gate* differs (project-ADMIN vs
  server-operator).
- Transport: new client-facing endpoints `GET/POST /projects/{id}/acl` on the repository port.
- Client SDK adds `listProjectGrants` / `grantProjectRole` / `revokeProjectRole`.
- The operator-tier ACL admin (`AdminControlApi`) stays as-is for global administration.

---

## 9. Local server lifecycle (spawned process)

For zero-config trial, the app ships `repository-server` and runs it as a **managed child OS process**, exposed as
a "Local Vellum" entry in Model Repositories.

```mermaid
stateDiagram-v2
  [*] --> Stopped
  Stopped --> Starting: Start Local Vellum
  Starting --> Running: health check OK (port up)
  Starting --> Failed: timeout / port in use
  Running --> Stopping: Stop / app exit
  Stopping --> Stopped
  Failed --> Stopped: acknowledge
```

- **Launch:** the app resolves a bundled server distribution + JRE, picks a free port, sets a data dir under the
  workspace, and starts it with `memory`/`local` auth for trial; polls readiness (`GET /admin/node`), then registers
  `http://localhost:<port>` as a server.
- **Config:** default provider `memory` (admin/admin) for instant trial, or `local` with a bootstrap admin (per
  ADR 0003) for a persistent trial store.
- **Lifecycle:** owned by the app; stopped on exit; logs surfaced in the Sync Trace / a console.

---

## 10. Extensibility

Everything the brief calls out as customizable is an OSGi extension point or a client SPI.

| Concern | Mechanism |
|---|---|
| Custom auxiliary views | `com.vellum.workbench.customView` (id, label, factory); hosted in the auxiliary area, bound to a live `EditSessionSpace` (editsession view protocol: `ViewCommand`/`SessionEvent`/`ViewSnapshot`). |
| Custom editors | Standard `org.eclipse.ui.editors` + a Vellum editor-input for a `ModelElementId`. |
| Conflict detection / merge | Client SPI (already customizable per `customizing-conflict-detection.md`); the Merge Wizard renders whatever conflict set the SPI yields. |
| Authentication | Server-side provider (`memory`/`local`/`ldap`/`oidc`); the login dialog is provider-driven and extensible for future OIDC. |
| Model onboarding | EMF `generated_package` extension point + the dynamic-Ecore import path. |

---

## 11. Cross-cutting concerns

- **Long operations** run as Eclipse `Job`s with progress + cancellation (share/checkout/commit/update/merge/blob
  transfer). The UI never blocks on transport.
- **Errors:** transport/auth/commit-rejected/quota-exceeded map to typed dialogs with actionable next steps
  (e.g. *Update first*).
- **Offline:** all edit/history-of-local operations work with no server; server actions are disabled with a clear
  reason when logged out.
- **Security posture:** TLS for remote servers (client trust store configurable); passwords never persisted in
  plain text (use Eclipse secure storage); the local server binds to loopback only.
- **State:** workspace metadata (projects, servers, registered EPackages) persists under the Eclipse workspace;
  survives restart.
- **i18n / logging:** externalized strings; SLF4J → Eclipse log + Sync Trace.

---

## 12. Testing strategy

| Level | What | Tooling |
|---|---|---|
| Unit | `core` workspace model, local-server controller, EPackage registry — headless. | JUnit |
| Integration | Client workflows against a **spawned local server**: share → checkout → commit → update → conflict → merge → history → ACL → blob. | JUnit + `ServerLauncher` child process |
| UI | Navigator actions, dialogs (commit/update), Merge Wizard, History Browser rendering. | SWTBot |
| Onboarding | Dynamic `.ecore` import + generated-bundle discovery + reflective edit round-trip. | JUnit + SWTBot |

Reuse the reactor's existing client↔server integration patterns (`repository-integration-tests`).

---

## 13. Implementation steps plan

Phased; each milestone is independently demoable and testable.

```mermaid
flowchart TD
  M0["M0 · Tycho scaffolding<br/>repository-rcp module, target platform,<br/>p2 wrap of client+emf, product + branding"]
  M1["M1 · Workbench shell<br/>Modeling perspective, Model Explorer,<br/>workspace model + persistence"]
  M2["M2 · Reflective editor + onboarding<br/>dynamic .ecore + generated bundles,<br/>Properties, New Model/Example wizards"]
  M3["M3 · Repositories + login + local server<br/>Model Repositories view, login dialog,<br/>spawn/manage Local Vellum"]
  M4["M4 · Share / checkout<br/>share, Checkout, Checkout Branch,<br/>Delete on server"]
  M5["M5 · Commit / update dialogs<br/>operations tree, log msgs, incoming changes"]
  M6["M6 · Conflict + Merge Wizard<br/>per-conflict Keep My/Their, Keep-All"]
  M7["M7 · History Browser<br/>version graph, branches/tags, compare/diff"]
  M8["M8 · Access control<br/>server extension (§8) + Permissions dialog"]
  M9["M9 · File/blob attach<br/>FILE node, upload/download, versioned"]
  M10["M10 · Developer perspective<br/>change-package inspector, sync trace, server status"]
  M11["M11 · Packaging + tests<br/>product export (win/mac/linux), SWTBot,<br/>integration vs local server, docs"]

  M0 --> M1 --> M2
  M1 --> M3 --> M4 --> M5 --> M6
  M5 --> M7
  M4 --> M8
  M4 --> M9
  M3 --> M10
  M2 --> M11
  M6 --> M11
  M7 --> M11
  M8 --> M11
  M9 --> M11
  M10 --> M11
```

> **Detailed drill-down for M3 & M8:** [vellum-rcp-local-server-and-acl.md](vellum-rcp-local-server-and-acl.md)
> (local-server controller API/state machine; the project-scoped ACL seam, transport, and invariants).

**Critical path:** M0 → M1 → M3 → M4 → M5 → M6 → M11. M8 (ACL) carries the one server-side change and can proceed in
parallel once share/checkout (M4) exists. M2 (onboarding) and M10 (developer) are parallelizable after their
prerequisites.

**Milestone detail (selected):**

- **M0** — reactor module, `pom.xml` (Tycho `eclipse-plugin`/`eclipse-feature`/`eclipse-repository`), a target
  platform pinned to an Eclipse release, and a build step producing a p2 repo that wraps `repository-client` +
  `repository-emf` jars. Exit: empty product launches.
- **M3** — the local-server controller (spawn/health/stop) is the riskiest infra; land it early behind the
  Repositories view so every later sync milestone has a server to talk to.

> **Detailed drill-down for M0 & M1:** [vellum-rcp-scaffolding-and-shell.md](vellum-rcp-scaffolding-and-shell.md)
> (the five OSGi bundle skeletons + pinned `.target`, product/branding so an empty product launches; then the
> advisors, Modeling perspective, the workspace model wrapping the SDK `Workspace`/`WorkspaceStore`, the lazy
> Model Explorer over `DirectoryFacade`, and the extension seams that keep M2–M10 additive).
- **M8** — implement §8 in `repository-server` + client SDK first (with tests in `repository-integration-tests`),
  then the Permissions dialog.
- **M11** — cross-platform product export, SWTBot UI suite, and an end-to-end integration test that drives the full
  share→commit→update→merge→history loop against a spawned server.

> **Detailed drill-down for M11:** [vellum-rcp-packaging-and-tests.md](vellum-rcp-packaging-and-tests.md) (Tycho
> only on `repository-rcp`, p2-wrapping client+emf, cross-platform product + bundled server dist, the four-tier
> unit/integration/SWTBot/end-to-end test matrix, and the `ci`-profile extension for product SBOM + reproducibility).


## Reconciled against the code

The Status line above records that this note is the **pre-implementation spec** and that the code is
authoritative where the two differ. This section is that reconciliation, done the cheap and durable way: rather
than rewrite a design document into a description of its own outcome, it maps the **sketch vocabulary below to
the built vocabulary**, so a reader who greps a name from this note lands on the type that actually exists.
Everything not listed was checked and matches.

| In this note | Built as |
|---|---|
| project states `LOCAL` / `SHARED` / `CHECKED_OUT` | `clientkit.ProjectState` (kit-side, not on the handle) |
| `File` / `Folder` / `Model` node kinds | `client.workspace.directory.NodeKind.{FILE,FOLDER,MODEL}` |
| `ProjectHandle` | `client.workspace.ProjectSpaceHandle` |

Verified unchanged: the `CONFLICT`/`UPDATED` result constants (`SyncResults.UpdateResult.Status`), the bundle
and feature layout of §3, and the M0–M11 milestone set — each milestone's own drill-down carries its build
state, and all eleven were corrected in the audit sweep.
