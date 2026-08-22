# Vellum Workbench — Comparison: Model Repositories view vs EMFStore's EMFStore Browser

- **Status:** **Comparison / gap analysis.** Feature-by-feature comparison of Vellum's **Model Repositories** view
  (`com.vellum.workbench.ui.modelRepositories`) against EMFStore's **EMFStore Browser** (`RepositoryView`,
  `org.eclipse.emf.emfstore.client.ui.views.RepositoryView`). Both are the "server catalog" surface — a two-level
  server → remote-projects tree — with history, permissions, and workspace editing delegated to other views. They
  diverge on **multi-server + admin + certificate management** (EMFStore's depth) versus **role-aware enablement,
  richer project metadata + conflict policy, and offline/reconnect** (Vellum's depth). §8 records the through-line;
  §9 is a prioritized roadmap for the gaps worth closing. **Roadmap items #1–#6 are now prototyped** (multi-server
  roots; per-node connect + session-aware handlers; saved-servers registry; Permissions from the project row; project
  history export/import; certificate management) — the view renders one root per server, commands act on the selected
  project's owning server, servers persist as saved definitions with an Add-via-Connect / per-node Connect / Remove
  Server lifecycle, a Permissions… command scopes the M8 ACL view to a remote project, a project's whole history
  exports to a file and re-imports as a new project, and a managed truststore of pinned certificates gates TLS trust
  (§9.1–§9.6). A history export is now also **self-contained** — it bundles the project's `.ecore` metamodel (B(iii),
  §9.7), so it can be re-imported on a workbench that lacks that metamodel; and the **server can serve a project's
  metamodel** on demand (B(i), §9.8) — stored as opaque bytes, uploaded at **share** and fetched-and-registered on
  **checkout** by a workbench that lacks it (server → transport → kit → RCP); and a **server-wide, content-addressed
  metamodel catalog** (B(ii), §9.9) de-duplicates that content — identical `.ecore` bytes are stored once and fetchable
  by nsURI server-wide (server → transport → kit). Of the remaining EPackage-registry work (#7), only full
  dynamic-EPackage registration remains (likely won't-do).
- **Related notes:** [vellum-rcp-share-checkout.md](vellum-rcp-share-checkout.md) (share/checkout flows),
  [vellum-rcp-local-server-and-acl.md](vellum-rcp-local-server-and-acl.md) (local server + permissions),
  [vellum-rcp-history-browser-tree.md](vellum-rcp-history-browser-tree.md) (the sibling history surface),
  [admin-operator-ui.md](admin-operator-ui.md) (operator/admin surface).
- **Grounded in (current code):**
  - Vellum view — `com.vellum.workbench.ui/src/com/vellum/workbench/ui/ModelRepositoriesView.java`; handlers under
    `…/ui/handlers/`, `…/ui/actions/`, `…/ui/dialogs/`; wiring in `com.vellum.workbench.ui/plugin.xml`; view-model
    `repository-clientkit/…/clientkit/repo/{ModelRepositoriesModel,RemoteProjectEntry,RemoteProjectDetails}.java`.
  - EMFStore reference (inspected zip) — `org.eclipse.emf.emfstore.client.ui` bundle:
    `…/views/emfstorebrowser/views/*` (server wizard, certificate + create-project dialogs),
    `…/views/historybrowserview/ESBrowserLabelProvider.java`, `…/ui/handlers/*`, `…/ui/controller/UI*Controller.java`,
    and its `plugin.xml`. The `RepositoryView` **widget/content provider itself is contributed by the external ECP
    navigator** and is not in the bundle; the bundle provides the label provider, the popup/command contributions,
    the handlers, and the controllers/dialogs.

---

## 1. The two surfaces at a glance

| | EMFStore Browser (`RepositoryView`) | Vellum Model Repositories |
|---|---|---|
| Role | Multi-server **admin console** | Single-connection, sync-aware **client surface** |
| Tree | N servers → remote projects | 1 server → remote projects |
| Server mgmt | add / edit / remove / login / logout **per node**; certificate manager | **global** Connect / Disconnect / Reconnect; TLS toggle |
| Admin in-view | Manage Users/Groups, Register EPackage, export/import history | none in-view (ACL is a separate view) |
| Project metadata | HEAD revision # + id | head + author + message + branches + **your role** + **conflict policy** |
| Resilience | — | offline-first, connectivity monitor, queued-commit drain |

Both trees are strictly **two levels**, projects are leaves, and neither expands into models, versions, or branches.
Neither has double-click-to-open, a Refresh button, filtering, drag-and-drop, or inline rename. In both products the
tree is the *catalog*; the verbs live in commands.

---

## 2. Tree structure & node types

| Aspect | EMFStore | Vellum |
|---|---|---|
| Root nodes | **N** `ServerInfo` roots (one per registered repository) | **1** `RepositoryServerNode` (doc: "room for several later") |
| Child nodes | `ProjectInfo` (remote project), parent via EMF containment `eContainer()` | `RemoteProjectEntry` (remote `RemoteProject` ⨯ local `ProjectSpaceView`) |
| Input holder | ECP navigator input | private `RepositoryRoot` record (guards a `localhost→localhost→…` recursion / stack overflow) |
| Label model | EMF `AdapterFactoryLabelProvider` (`ESBrowserLabelProvider`) | plain `LabelProvider` (`ServerTreeLabels`) |
| Server label | `<url> [<name>]` | `<host>` (+ ` [id]` when configured id ≠ host) |
| Checked-out state | **none** — state shown only via command visibility | **`(checked out)`** text suffix when `localNode != null` |
| Icons | `ServerInfo.gif`, `prj_obj.gif` | `server.svg`, `project.svg` (no shared-vs-local variant, no overlay decorators) |
| Local-only projects | not listed (server catalog) | not listed (server catalog; local-only shows in Model Explorer) |

Neither side uses an `ILabelDecorator` overlay. EMFStore conveys *all* state through enabled/visible commands; Vellum
adds exactly one plain-text state marker (`(checked out)`).

---

## 3. Server / session management

| Feature | EMFStore | Vellum |
|---|---|---|
| **Register N servers** | ✅ New Repository… (always-visible entry) → `AddServerHandler`/`UIAddServerController`, persisted `ServerInfo` | ❌ single connection only |
| **Edit server** | ✅ Server Properties → `NewRepositoryWizard` (name/URL/port/cert); invalidates sessions on change | ❌ (re-open Connect dialog) |
| **Remove server** | ✅ Remove Repository → `UIRemoveServerController`; blocked if a local project is still bound | ❌ |
| **Login / Logout** | ✅ **per-server-node** commands, toggled by `serverInfoIsLoggedIn` tester | ✅ but **global** Connect/Disconnect (menu + toolbar), not on the node |
| Connect dialog | `LoginDialog` — user/pass, save-password, pick a known usersession | `ConnectDialog` — host/port/**TLS**/user/pass, prefilled from `VellumPreferences`, `PlaintextConnectionGuard` |
| Credential storage | per-usersession save-password | Equinox `EquinoxSecureCredentialStore` (opt-in remember) |
| **Certificate / keystore mgmt** | ✅ rich — `CertificateSelectionDialog`: list aliases, X.509 details, **Import…**, **Delete**, per-server alias; default cert on first run | ✅ prototyped (§9.6) — Certificates preference page: list/Import…/Remove over a managed truststore that gates TLS trust (no per-server alias yet) |
| **Reconnect / offline-first** | ❌ | ✅ `ReconnectHandler` (active `/readyz`) + `ConnectivityMonitor` (ONLINE/OFFLINE/CHECKING); drains queued offline commits; `ClientSession` transparent re-auth |
| **Change own password** | via admin Manage Users/Groups | ✅ self-service `ChangePasswordHandler` (admin port; server revokes sessions) |
| Session provider | `BasicUISessionProvider` extension | `RepositorySession` record (connection + http client + gateways) published via `WorkbenchSession` |

EMFStore's model is **N persisted servers, each independently logged in**. Vellum's is **one live session** that
lights the view up on connect and empties it on disconnect — thinner on server bookkeeping, but with an offline-first
runtime EMFStore's browser has no equivalent of.

---

## 4. Project lifecycle

| Feature | EMFStore | Vellum |
|---|---|---|
| Create **remote** project | ✅ true create-empty-on-server — `CreateProjectOnServerHandler` → `server.createRemoteProject(name)` (admin + logged in) | 🔸 **composed** — New Project… = `WorkspaceView.createLocal` + `ShareActions.shareLocal` (mints v0, caller becomes ADMIN); no bare create-on-wire primitive |
| Create **local** project | ✅ workspace-level command (`UICreateLocalProjectController`) | ✅ New Local Project… (offline; shows in Model Explorer, not this view) |
| **Share** local → server | ✅ but on `ProjectSpace`/ECP navigator selection, not the RepositoryView popup | ✅ but on **Model Explorer** `ProjectSpaceView` (`ProjectState.LOCAL`), not this view; calls `refreshAllAsync` so the promoted project appears |
| **Checkout** (HEAD) | ✅ `UICheckoutController`; prompts local name | ✅ `CheckoutHandler` at `Branch.DEFAULT` |
| **Checkout Branch…** | ✅ `BranchSelectionDialog` then checkout branch head | ✅ `CheckoutBranchHandler` — `ElementListSelectionDialog` over `client.branches(projectId)` |
| **Delete on server** | ✅ `UIDeleteRemoteProjectController` + confirm (admin) | ✅ `DeleteProjectHandler` + **typed-confirmation** (retype the project id) (admin) |
| **Project Properties** | 🔸 minimal — HEAD revision # + project id (`UIShowProjectPropertiesController`) | ✅ **rich** — head version (short hash) + author + latest message, **branch count + names**, **your role**, and an **editable per-project conflict-policy combo** (`ConflictPolicyService`) |

Both compose the *same primitives* differently: EMFStore has a first-class "create empty remote project"; Vellum
folds create-then-share into one **New Project…** and treats a never-shared project as a local-only workspace node.

---

## 5. Admin & data operations

| Feature | EMFStore | Vellum |
|---|---|---|
| **Manage Users / Groups / ACL** | ✅ `ManageOrgUnitsDialog` via `AdminBroker` — full org-unit + ACL admin, on the server node | ❌ **in this view** — ACL editing lives in the separate `PermissionsView` (`…ui.permissions`), targeted from Model Explorer |
| **Register EPackage** (dynamic model) | ✅ `UIRegisterEPackageController` on the server node | ◑ partial — no dynamic-EPackage UI, but a history export bundles & registers the project's metamodel (B(iii) §9.7); full registration likely won't-do |
| **Export / Import project history** | ✅ admin-gated (`UIExportController`/`UIImportController`) | ✅ prototyped (§9.5) — Export History… / Import History…; **self-contained** (bundles the `.ecore` metamodel, B(iii) §9.7) |
| Export/import project / changes / workspace | ✅ command family (`Export*Handler`/`Import*Handler`) | ❌ |
| Enablement testers | `serverInfoIsLoggedIn`, `isServerAdmin`, `projectIsShared`, `projectHasLocalChanges`, … | `isConnected`, `remoteProjectSelected/Readable/Admin` (expressions) |
| **Role resolution** | synchronous property testers | ✅ **async off-thread** (`vellum-remote-roles` daemon → `RemoteRoles` cache → `requestEvaluation`); READER default, re-evaluates when ADMIN lands |

This is the sharpest asymmetry: EMFStore's browser doubles as the **server administration console** (users, groups,
ACLs, EPackage registration, whole-history import/export). Vellum keeps the repositories view a *client* surface and
pushes administration to dedicated operator/permissions surfaces.

---

## 6. Interaction & enablement

| Aspect | EMFStore | Vellum |
|---|---|---|
| Double-click / default-open | ❌ (checkout is menu-only) | ❌ (checkout is menu-only) |
| Explicit Refresh button | ❌ (programmatic) | ❌ (programmatic `refresh()` / `refreshAllAsync()` / re-fire session) |
| View toolbar | ❌ (all in popup) | ❌ (three global toolbars, not on the view) |
| Keyboard shortcuts | ✅ commit `Alt+C`, update `Alt+P`, deleteProject `Alt+Delete`, properties `Alt+E` | — (commands via menus) |
| Filtering / search / DnD / inline rename | ❌ | ❌ |
| Multi-select | (ECP-owned) | ✅ `SWT.MULTI` (handlers act on first `RemoteProjectEntry`) |

---

## 7. Net differences

**Only in EMFStore Browser**
- Multiple registered servers as tree roots; add / edit / remove server.
- **Per-server** certificate alias and a default-certificate concept (Vellum now has a workbench-wide certificate
  manager — import/delete + TLS trust gating, §9.6 — but not per-server binding).
- Per-server-node Login / Logout.
- **Manage Users/Groups (org-unit + ACL admin)** in-view.
- **Register EPackage** (dynamic metamodel) on the server.
- A wider export/import command family (project/changes/workspace); Vellum now has **project-history** export/import
  (§9.5) but not the rest.
- A first-class **create-empty-remote-project** primitive.

**Only in Vellum Model Repositories**
- `(checked out)` state decoration on project rows.
- **Offline-first**: Reconnect + `ConnectivityMonitor` + queued-commit drain + transparent re-auth.
- Self-service **change password**.
- **Role-aware async enablement** (READER default, upgrades when ADMIN resolves).
- Far richer **Project Properties** (branches, your role) with an **editable per-project conflict policy**.
- **Typed-confirmation** delete-on-server.
- TLS toggle + plaintext-connection guard + secure credential store in the connect flow.

**Parity (both — often delegated to another view)**
- Two-level server → project tree; projects are leaves.
- Checkout + Checkout-Branch.
- Delete-on-server (admin-gated).
- Share (wired to a *workspace* selection, not the repositories view, in **both** products).
- Project Properties command (depth differs).
- No double-click-open, no Refresh button, no filtering, no DnD.
- History and permissions in **separate** views.

---

## 8. The architectural through-line

EMFStore's browser is a **multi-server administration console**: its depth is in *managing the servers and the
server* — registering repositories, certificates, users, groups, ACLs, dynamic EPackages, and moving whole histories
in and out. State is expressed almost entirely through **command visibility** driven by property testers, and the tree
widget itself is owned by the external ECP navigator.

Vellum's Model Repositories view is a **single-connection, sync- and role-aware client surface**: thinner on server
and admin bookkeeping, but thicker where a *working* client feels it — offline resilience, connectivity state, role
gating that resolves off the UI thread, and project metadata (branches, role, conflict policy) surfaced right on the
project. Administration is deliberately *not* here; it lives in the operator/permissions surfaces
([admin-operator-ui.md](admin-operator-ui.md), `PermissionsView`).

Neither is a superset of the other. The interesting gaps are the EMFStore admin/multi-server capabilities Vellum has
chosen (so far) to keep out of this view.

---

## 9. Gap analysis & recommended roadmap

Ordered by value-to-cost. Each item notes where it would live so the view stays a *client* surface rather than
absorbing EMFStore's whole admin console.

### 9.1 Multi-server roots (P1) — **prototyped**

The view now renders **one root per connected server**, not one connection total. What changed:

- **`WorkbenchSession` gained a session registry** — `addRepositorySession` / `removeRepositorySession` /
  `repositorySessions()` — alongside the existing "active" session. `repositorySession()` still returns the active
  connection, so every existing handler (Checkout, Delete, Commit, …) is untouched; `setRepositorySession(session)`
  keeps its single-connection replace-all semantics (used by the tests and the re-fire hooks).
- **`ModelRepositoriesView`** holds a `Bound(session, model)` per server, builds one `ModelRepositoriesModel` for each,
  and renders a `RepositoryServerNode` per connection. The recursion-guard holder (`RepositoryRoot`) now wraps the
  **list** of roots; `getElements` returns them all. Role resolution iterates every bound server's projects.
- **Root labels are `host:port`** so two servers on the same host (e.g. two local servers) are distinguishable.
- **`ConnectHandler`** appends (`addRepositorySession`) instead of replacing, and Connect is no longer gated on
  `isDisconnected` (it is always available — the first Connect opens a server, a later one adds another root).
  **`DisconnectHandler`** drops only the active server; the last remaining one becomes active, and the views empty only
  when the final server disconnects.

![The Model Repositories view with two server roots, localhost:39283 (server-a-project) and localhost:42945 (server-b-project), each carrying its own checked-out project — one root per connected server.](images/model-repositories-multi-server.png)

*Two live in-process servers, one root each — `MultiServerRootsLiveTest` (SWTBot under xvfb).*

Handlers acting on the active session — the original P1 limitation — is **now fixed by §9.2** (they resolve the
selected project's owning server). Still open: `RemoteRoles` is keyed by bare `projectId`, so identical project ids
across servers would collide (key it by `(serverId, projectId)`), and there is no saved-servers registry yet (#3) —
roots are live sessions only, not persisted server definitions.

### 9.2 Per-node connect + session-aware handlers (P2) — **prototyped**

With more than one root, "the active session" is no longer a safe default for a command. Two changes close that:

- **Session-aware handlers.** `Checkouts.sessionFor(event)` resolves the **selected project's owning server** — the
  view (`ModelRepositoriesView.sessionFor(RemoteProjectEntry)`) finds which bound server lists the selected entry and
  returns that session, falling back to the active one only when nothing is selected. Checkout, Checkout Branch,
  Project Properties, and Delete-on-server all route through it, so a command on a project under server B acts on
  server B even when server A is active. (`DeleteProjectHandler`/`NewProjectHandler` also stopped re-firing the whole
  session — a `setRepositorySession` re-fire would have collapsed the multi-server registry — and now re-list via
  `refreshAllAsync`.)
- **Per-node Disconnect.** Each `RepositoryServerNode` carries its `RepositorySession`, so a **Disconnect Server**
  context command on a root logs out and removes **just that** server (`DisconnectServerHandler`, gated by a
  `serverNodeSelected` expression); the last remaining server becomes active. The global **Connect…** stays the
  add-a-server entry point.

`MultiServerRootsLiveTest` now also asserts each server's project resolves to its own session, and drives the real
Disconnect Server command on one root to confirm only that server drops.

Per-node **Login/Reconnect** of a *logged-out* server — the one deferral above — is delivered by **§9.3**. With handlers
now entry-resolved, keying `RemoteRoles` by `(serverId, projectId)` is the remaining collision cleanup (still bare
`projectId`).

### 9.3 Saved-servers registry (P3) — **prototyped**

Server roots are no longer just live sessions; they are **persisted definitions** that outlive a connection:

- **`SavedServer` + `SavedServerRegistry`.** A `SavedServer(host, port, tls, user)` — no secret — is persisted to the
  workbench preference store (a tab-delimited line per server, written only through `VellumPreferences`). The registry
  CRUDs them (`all`/`find`/`upsert`/`remove`) and fires listeners so the view rebinds on a change.
- **Union roots.** `ModelRepositoriesView` now builds roots from the **union** of saved servers and live sessions,
  keyed by `host:port`: a saved server with a live session is a **connected** root that lists its projects; a saved
  server with no session is a **disconnected** root, still shown and labelled `(not connected)`.
- **Lifecycle.** **Connect…** (global) now *saves* the server as it connects (Add-via-Connect). **Disconnect Server**
  drops the live session but **keeps** the saved root (it becomes disconnected, not gone). **Connect** (per-node, on a
  disconnected root) re-connects from the stored coordinates via a prefilled dialog — only the password is needed.
  **Remove Server…** forgets the definition, **blocked while a local project is still checked out from that server**
  (`Checkouts.checkedOutFrom`, EMFStore's remove guard).

![The Model Repositories view with a saved-but-disconnected server root "localhost:41613 (not connected)" above a connected "localhost:42003" listing its checked-out project — a server persists as a re-connectable definition after Disconnect.](images/model-repositories-saved-servers.png)

*A saved, disconnected server root (top) alongside a connected one — `MultiServerRootsLiveTest` disconnects one server and confirms its definition persists, then removes it.*

`MultiServerRootsLiveTest` drives the real Disconnect Server command (root stays, now `(not connected)`, definition
persists), asserts the checkout guard blocks removal, and removes the saved server (its root disappears).

**Deferred:** **Edit Server…** (change a saved server's coordinates in place) is not built — today you Remove and
re-Connect. A saved definition also persists across restarts by virtue of the preference store, but reconnect on
startup is manual (there is a separate auto-reconnect preference for the last server). `RemoteRoles` is still keyed by
bare `projectId`, and the remove guard is host-scoped (conservative for two servers sharing a host).

### 9.4 Permissions from the project row (P4) — **prototyped**

The M8 ACL surface (`PermissionsView` + `AclGateway`, with the last-admin invariant) already existed but was reachable
only from Model Explorer workspace nodes. A **Permissions…** command on the Model Repositories popup now scopes it to
the selected **remote** project — parity with EMFStore's per-project Manage Users/Groups entry point, reusing the view
rather than a second admin surface:

- `PermissionsView.showProject(projectId, session)` binds by **projectId on a specific server session** — so the target
  need not be checked out locally, and the ACL is read on the project's **owning** server (P2 session-awareness), not
  merely the active connection.
- `ShowRemotePermissionsHandler` resolves the selected `RemoteProjectEntry` and its owning session
  (`Checkouts.sessionFor`), opens the view, and scopes it. The command is **admin-gated** (`remoteProjectAdmin`).

![The Permissions view opened from the Model Repositories view, scoped to the shared remote project and listing the grant alice → ADMIN with Grant / Change Role / Revoke actions.](images/model-repositories-permissions.png)

*Permissions… on a remote project row opens the M8 ACL view scoped to it — `RemotePermissionsLiveTest`.*

`RemotePermissionsLiveTest` shares a project (making the caller its ADMIN), selects its remote row, waits for the ADMIN
role to resolve (the gate), runs the command, and confirms the Permissions view lists the admin grant.

### 9.5 Export / import project history (P5) — **prototyped**

A project's whole version graph can now be exported to a file and re-materialized on any server — parity with
EMFStore's Export/Import Project History, spanning server → transport → kit → RCP:

- **Server.** `RepositoryService.exportHistory(projectId)` serializes **every** version (change packages and
  snapshots included), the branch heads, and the metamodel id into a self-describing bundle via a new
  `ProjectHistoryBundle` that reuses the stable `BinaryVersionCodec` per version. `importHistory(projectId, bundle)`
  re-materializes it **verbatim** through a new `VersioningEngine.importHistory` (versions inserted in sequence order
  with their original ids/links/snapshots — nothing re-minted). `SecuredRepositoryService` gates export on
  `ADMINISTER` (whole-graph extraction) and import as a new project on authentication + `grantOwner` (the `share`
  precedent — a fresh project has no prior ACL).
- **Transport.** New `GET /projects/{id}/exportHistory` (bundle base64-in-JSON) and `POST /projects/{id}/importHistory`
  endpoints, with matching `RepositoryHttpClient.exportHistory/importHistory`.
- **Kit.** `RepositoryGateway.exportHistory/importHistory` (default-unsupported; the HTTP binding delegates to the
  client).
- **RCP.** **Export History…** on a remote project row (admin-gated) writes a `.vellumhistory` file;
  **Import History…** on a connected server root reads one, prompts for a new project id, and creates the project on
  that server (P2 session-aware — both act on the selected node's owning server). The export is now **self-contained** —
  it also bundles the project's `.ecore` metamodel (§9.7), so it re-imports on a workbench that lacks that metamodel.

`ProjectHistoryExportImportTest` (server) round-trips a trunk+branch+merge graph verbatim into a fresh server;
`HistoryExportImportLiveTest` (RCP) exports over the real gateway → HTTP → secured server, writes/reads the bundle
file as the handlers do, imports as a new project, and confirms the server lists it with the same head — then binds
the live Model Repositories view and captures both projects under the server root.

![The live Model Repositories view after an export/import round-trip: under the server root localhost:34545, the original "export-scenario (checked out)" and its imported "export-scenario-copy" both appear as projects.](images/model-repositories-history-export-import.png)

*The round-trip in the live view — the original project and its imported copy side by side under the server root (`HistoryExportImportLiveTest`).*

**Deferred:** the bundle is base64-in-JSON on the existing request/response path — fine for the prototype, but a
production path should **stream** binary for very large histories (the blob endpoints already show the pattern). The
gateway methods are also not yet in the conformance TCK (only the HTTP binding implements them).

### 9.6 Certificate management (P6) — **prototyped**

A user-managed truststore of pinned/self-signed server certificates now lets the workbench connect securely to a
self-hosted server — the Vellum counterpart to EMFStore's certificate manager:

- **`TrustStoreManager` (kit).** A file-backed PKCS#12 truststore: `importCertificate` (PEM/DER, under an alias),
  `deleteCertificate`, `certificates()` (alias, subject, issuer, validity), and `sslContext()`. Trust is **additive** —
  a certificate is accepted when either the JDK default trust (public CAs) or the managed store accepts it, so
  importing a self-signed certificate never disables normal public-CA validation.
- **Connect wiring.** `RepositoryConnector` uses the workbench truststore (`VellumTrustStore`) for the TLS
  `SSLContext` on every `https` connect, so an imported certificate takes effect immediately; an empty truststore
  leaves public-CA validation unchanged.
- **RCP.** A **Certificates** preference page lists the imported certificates and offers **Import…** (a certificate
  file → alias) and **Remove**.

![The Certificates preference page listing an imported server certificate: alias vellum-demo-server, subject CN=localhost,OU=Vellum, expiring 2036-07-31, with Import… and Remove buttons.](images/certificates-preference-page.png)

*The Certificates preference page over the managed truststore — `CertificatesPreferenceLiveTest`.*

`CertificateTrustGatingTest` (integration) proves it actually **gates TLS**: a self-signed HTTPS server is rejected by
default and connects only after its certificate is imported (and is rejected again after removal);
`CertificatesPreferenceLiveTest` (RCP) drives the preference page over the managed truststore; and
`CertificateTrustLiveTest` (RCP) drives the whole thing through the **live** view — connecting to a self-signed HTTPS
server via the real `RepositoryConnector` fails before the certificate is imported and succeeds after, at which point
the secured server root appears in the Model Repositories view.

![The live Model Repositories view connected over TLS to a self-signed HTTPS server: the root localhost:34071 lists its checked-out tls-scenario project, "Online" — the connection succeeded only after the server's certificate was imported into the managed truststore.](images/model-repositories-tls-trusted.png)

*Certificate trust gating in the live view — the self-signed HTTPS server connects (and its root appears) only after its certificate is imported (`CertificateTrustLiveTest`).*

**Deferred:** no **per-server certificate alias** (EMFStore binds a specific alias to a server) — the managed
truststore is workbench-wide; and no in-page X.509 detail view or default-certificate concept. The truststore is a
convenience over the JDK default trust, appropriate now that TLS + a self-hosted deployment mode is exercised end to
end.

### 9.7 Self-contained history export — bundle the metamodel (B(iii)) — **prototyped**

The history export (§9.5) is now **self-contained**: it carries the project's metamodel with it, so a `.vellumhistory`
file can be imported on a workbench that has never seen that metamodel — the narrow, high-value slice of the
EPackage-registry question (#7) worth taking now, without adopting EMFStore's full dynamic-EPackage story.

The server stays **metamodel-agnostic** (ADR 0004/0008): it stores neutral string-typed structured projects and never
holds an `.ecore`. So the bundle is assembled and unpacked **entirely on the client**, wrapped *around* the server's
`exportHistory`/`importHistory` — the server sees only opaque history bytes, exactly as before.

- **Container (`PortableHistoryBundle`, client-kit EMF).** Wraps the server's opaque history bytes together with the
  project's metamodel content — one or more `.ecore` blobs keyed by namespace URI. Format: `'V' 'P'` + version byte,
  length-prefixed history, then a count and, per metamodel, its nsURI and length-prefixed `.ecore`. `isPortable(bytes)`
  lets an importer accept either a wrapped bundle or a plain (metamodel-less) history, so old exports still import.
- **Metamodel serialization (`EmfMetamodels`, client-kit EMF).** `toEcore(EPackage)` serializes the metamodel and every
  package it reaches (a *copy*, never detaching the live one; the ubiquitous Ecore package is skipped) to `.ecore`
  bytes; `fromEcore` reloads them reflectively. `registerInto(MetamodelRegistry, blobs)` registers only the nsURIs the
  client cannot already resolve — a client that already has a metamodel keeps its own, richer generated one. A
  metamodel is **data** (EClasses/EAttributes), so it round-trips as XMI and loads reflectively; no generated code is
  ever serialized or executed.
- **RCP.** Because bundling needs the workbench metamodel registry, the **Export/Import History** handlers moved from
  the UI bundle into the EMF layer (`com.vellum.workbench.emf`, which may depend on the EMF client-kit; the UI bundle
  cannot). Their non-UI core is a single collaborator, **`HistoryPortability`**: `exportBytes(session, projectId)`
  assembles the (self-contained or plain) export, and `importBytes(session, projectId, fileBytes)` registers a bundled
  metamodel into the workbench (and persists it) **before** the history reaches the server, returning which nsURIs it
  registered. The handlers own only the `FileDialog`/message interaction and delegate everything that touches the
  session, the bundle, and the registry — so the whole wiring is exercised end-to-end without driving a native dialog.
  On export, when the workbench can resolve the project's metamodel it is bundled and the user is told the export is
  self-contained; on import, the imported project is openable immediately even if the workbench lacked its metamodel.
  Both commands also take optional `path` (and, for import, `projectId`) command parameters: when supplied, the handler
  uses them and skips the Save/Open/id dialogs and the confirmation dialog — so the commands are scriptable through the
  command service, not only pointer-driven. A **Quick Export History** menu item reuses that seam from the UI: it
  contributes the same `exportHistory` command with the `path` parameter set to an `@default` sentinel, so the handler
  writes to `~/vellum-exports/<project>.vellumhistory` with no Save prompt (still confirming the path) — a one-click
  export beside the dialog-driven one.

`PortableHistoryBundleTest` (kit) proves the fresh-client path with a **dynamic** metamodel absent from the global
registry: a bundled metamodel registers on a client that lacked it and its structure resolves, while a client that
already has the metamodel keeps its own. `HistoryExportImportLiveTest.bundlesTheProjectsMetamodelIntoASelfContainedHistoryExport`
(RCP) proves it over the **real** server stack: real exported history + the real extlibrary metamodel pack → file →
unpack recovers the exact history bytes plus the metamodel, the bundled bytes alone reconstruct the metamodel's
structure (no registry involved), and the unpacked history still imports onto the metamodel-agnostic server.

`SelfContainedHistoryLiveTest` (RCP) then shows it in the **live** Model Repositories view, using a *dynamic* metamodel
(`http://vellum.test/selfcontained/1.0`) that is **absent from the global registry** — so "a workbench that lacks the
metamodel" is literally true, not staged. It shares a project of that type, exports and packs it to a
`.vellumhistory` file (asserting the file on disk `isPortable`), proves a fresh `MetamodelRegistry` that could **not**
resolve the metamodel gains it — with its `Note` structure — from the file alone, imports the history onto the
metamodel-agnostic server, and captures both the original and the self-contained copy under the server root:

![The live Model Repositories view after a self-contained export/import round-trip: under the server root localhost:36639, the original "notes-scenario (checked out)" and its re-imported "notes-scenario-shared" both appear — the copy was imported from a .vellumhistory file that carried its dynamic metamodel, on a workbench that did not otherwise have it.](images/model-repositories-self-contained-history.png)

*Self-contained history in the live view — a project on a dynamic metamodel the workbench does not have is exported to a
portable `.vellumhistory` file that carries the metamodel, then re-imported (`notes-scenario-shared`) with the metamodel
registered from the file alone (`SelfContainedHistoryLiveTest`).*

`HistoryHandlersEndToEndLiveTest` (RCP) closes the loop through the handlers' **own** code: it drives
`HistoryPortability.exportBytes`/`importBytes` — the exact core the Export/Import commands run — over the real gateway →
HTTP → secured server and the **live `WorkbenchMetamodels` registry**. Exporting a project whose metamodel the workbench
*has* (extlibrary) yields a self-contained bundle; importing a bundle whose metamodel the workbench *lacks* (a dynamic
metamodel) registers it into the workbench registry before the history reaches the server, and the imported project then
resolves its structure and lands on the server.

Finally, `HistoryCommandServiceLiveTest` (RCP) invokes the commands **through the Eclipse command service**, not the
handler cores: it selects the real tree nodes and runs `com.vellum.workbench.ui.exportHistory` / `importHistory` by id
as a `ParameterizedCommand`, so the whole dispatch fires — command → `enabledWhen` gating → the registered handler's
`execute` → `HistoryPortability`. Optional `path`/`projectId` command parameters stand in for the Save/Open/id dialogs
(a handler invoked with them writes/reads that path and skips the confirmation dialogs), so the flow runs headlessly.
It exports the selected remote project to a file, then imports it back on the selected server root as a new project:

![The live Model Repositories view after export and import were driven through the command service: under the server root localhost:41233, the original "command-scenario (checked out)" and its "command-scenario-copy" both appear.](images/model-repositories-history-command-service.png)

*Export/Import driven through the command service — selecting the project row runs `exportHistory` to a file, then
selecting the server root runs `importHistory` back (`command-scenario-copy`), all via `ParameterizedCommand`
(`HistoryCommandServiceLiveTest`).*

![The Quick Export History confirmation in the live view: "Exported command-scenario (… bytes) to /root/vellum-exports/command-scenario.vellumhistory. Its metamodel is bundled, so it can be imported on a workbench that does not have it.", over the Model Repositories view with the project checked out.](images/model-repositories-quick-export.png)

*Quick Export History — the same `exportHistory` command with the menu's `@default` path parameter writes to
`~/vellum-exports/<project>.vellumhistory` with no Save dialog, confirming the location (`HistoryCommandServiceLiveTest`).*

**Deferred:** the metamodel is bundled by value on every export — no de-duplication against what the importer already
has (the importer decides at register time instead); and persistence of a newly registered metamodel is best-effort.

### 9.8 Per-project metamodel attachment (B(i)) — **prototyped (server → transport → kit → RCP)**

B(iii) makes an *export file* self-contained; B(i) makes the *server* able to hand a client the metamodel it lacks, so
a checkout of a project whose metamodel this workbench never had can still resolve. It generalizes B(iii) from a file
to a per-project attachment, and it holds the **metamodel-agnostic invariant** (ADR 0004/0008) exactly: the server
stores the `.ecore` as **opaque bytes and never parses them** — the wrapping and the dynamic registration stay on the
client, around the server's opaque store.

The **checkout sequence** below shows where this fires. The transport checkout pulls the project; then
`Checkouts.ensureMetamodel` reads the project's metamodel id (**record B**, set at share) and — only when the client
can't already resolve it — downloads and registers the `.ecore`. A **generated** metamodel (on EMF's global
`EPackage.Registry`) resolves with no download; a **dynamic** `.ecore` this workbench never had is fetched (catalog
B(ii), then per-project B(i)) and registered. The materialized node itself carries `Structure.METAMODEL_NS_URI`
(**record A**), which is what *opening* a model later resolves against.

```mermaid
sequenceDiagram
  participant CH as Checkouts (RCP)
  participant K as Kit (WorkspaceActions)
  participant CL as Vellum client
  participant S as Vellum server
  participant R as Metamodel registry (local)
  CH->>CL: checkout(proj, branch)
  CL->>S: GET snapshot + change history
  S-->>CH: CheckoutResult
  Note over CH,K: ensureMetamodel — best-effort (checkout still lands if it fails)
  CH->>K: ensureMetamodel(proj)
  K->>CL: metamodelOf(proj)
  CL->>S: GET /projects/{id}/metamodel
  S-->>K: nsURI  (record B, set at share)
  K->>R: isRegistered(nsURI)?
  alt generated, or already loaded
    R-->>K: yes — nothing to fetch
  else dynamic .ecore, unknown to this client
    K->>CL: catalogMetamodel / downloadMetamodel
    CL->>S: GET .ecore  (catalog B(ii), then per-project B(i))
    S-->>K: .ecore bytes  (stored opaquely at share)
    K->>R: register(ecore) — fromEcore + persist to disk
  end
  CH->>K: workspace.checkout(...)
  Note over K: materialize node — carries METAMODEL_NS_URI (record A)
```

- **Server.** `PersistenceProvider.setMetamodelContent`/`metamodelContent` (default no-op; `InMemoryPersistenceProvider`
  keeps a defensive-copied `byte[]` per project, cleared on delete). `RepositoryService.uploadMetamodel`/
  `downloadMetamodel` pass the bytes through; `SecuredRepositoryService` gates **upload on ADMINISTER** (the metamodel
  defines the shape of every model in the project) and **download on READ** (the checkout-time fetch).
- **Transport.** A `metamodelContent` route — `POST` uploads, `GET` downloads — base64-in-JSON on the existing path (as
  `exportHistory` does), with matching `RepositoryHttpClient.uploadMetamodel`/`downloadMetamodel`.
- **Kit.** `RepositoryGateway.uploadMetamodel`/`downloadMetamodel` (default-unsupported; the HTTP binding delegates to
  the client). `EmfMetamodels.toEcoreBundle(EPackage)` serializes a metamodel and every package it reaches into one
  self-consistent `.ecore` blob (via `EcoreUtil.copyAll`, so cross-package references survive), the mirror of
  `fromEcore`.

`MetamodelAttachmentOverHttpTest` (integration) proves the whole path over a real `RepositoryHttpServer`: a project is
shared with a **dynamic** metamodel absent from the global registry and its `.ecore` uploaded; the server serves the
bytes back **verbatim** (it never parsed them); a fresh client-side `MetamodelRegistry` that could not resolve the
nsURI gains it — with its `Note` structure — after registering the downloaded content; a project with no upload reports
no content; and download/upload are refused for a user without READ/ADMINISTER.

- **RCP.** The share/checkout flows drive it through a `MetamodelDistribution` seam that the EMF layer binds at start-up
  (the inversion the change-tree icons use — the `ui` bundle can't depend on the `emf` layer that owns the registry).
  `ShareActions.shareLocal` **publishes** the project's `.ecore` after sharing when the workbench can produce it;
  `Checkouts.checkout` calls `ensureMetamodel`, which **fetches-and-registers** the metamodel (and persists it) when the
  workbench cannot resolve the checked-out project's metamodel id — so a checkout of a project whose metamodel this
  workbench never had opens in the reflective editor. Both now **prefer the server-wide catalog** (B(ii), §9.9) —
  publishing to it at share and fetching from it on checkout — and **fall back to the per-project attachment** above when
  the server has no catalog. Every step is best-effort: share/checkout succeed unchanged when the EMF layer is absent
  (headless) or the server is older.

`MetamodelDistributionLiveTest` (RCP) proves both call sites over the real stack with dynamic metamodels absent from the
global registry: sharing a project **publishes** its `.ecore` to the catalog (served back byte-for-byte, and with **no
duplicate per-project copy** written), and `Checkouts.ensureMetamodel` on a project whose metamodel the workbench lacks
**fetches it from the catalog** and registers it — the workbench
then resolves it with its `Note` structure. `MetamodelDistributionLiveViewTest` then shows it in the **live** view: a
project shared on a dynamic metamodel this workbench never had is checked out, and because checkout fetched-and-registered
the metamodel it renders in the Model Explorer and appears under the server root:

![The live workbench after a B(i) checkout: the Model Explorer shows "dist-liveview-scenario [CHECKED_OUT]" expanded to its "Notes" model (a dynamic metamodel this workbench did not have, now rendered because checkout fetched it), and the Model Repositories view lists "dist-liveview-scenario (checked out)" under the server root localhost:33773.](images/model-metamodel-distribution-checkout.png)

*B(i) in the live view — a project on a metamodel the workbench lacked is checked out; its `Notes` model renders because
checkout fetched-and-registered the metamodel from the server (`MetamodelDistributionLiveViewTest`).*

### 9.9 Server-wide metamodel catalog (B(ii)) — **prototyped (server → transport → kit → RCP)**

B(i) attaches a metamodel to each project; B(ii) is the <b>de-duplication</b> layer over it — one server-wide catalog,
keyed by nsURI and <b>content-addressed by hash</b>, so identical {@code .ecore} bytes are stored once however many
projects share the metamodel (and a client can fetch a metamodel by nsURI server-wide, not only per project). It keeps
the metamodel-agnostic invariant exactly: the server stores the bytes opaquely and never parses them.

- **Server.** `PersistenceProvider.putCatalogMetamodel`/`catalogMetamodel`/`catalogMetamodelHash`/`catalogNsUris`
  (default no-op; `InMemoryPersistenceProvider` keeps a `hash → bytes` blob map plus a `nsURI → hash` index, so
  `putCatalogMetamodel` SHA-256s the bytes and stores the blob only if that hash is new — the content-addressed dedup).
  `RepositoryService` passes them through; `SecuredRepositoryService` requires only an **authenticated session** (the
  catalog is a shared schema store, not project data — unlike B(i), which is READ-gated per project).
- **Transport.** A top-level `metamodels` route (not project-scoped): `POST` publishes `{nsUri, content}` → `{hash}`,
  `GET /metamodels?nsUri=…` → `{content, hash}`, `GET /metamodels` → `{nsUris}`. Matching
  `RepositoryHttpClient.putCatalogMetamodel`/`catalogMetamodel`/`catalogMetamodelHash`/`catalogNsUris`.
- **Kit.** `RepositoryGateway.publishMetamodel`/`fetchCatalogMetamodel` (default-unsupported; the HTTP binding
  delegates).

`MetamodelCatalogOverHttpTest` (integration) proves it over a real server: re-publishing the same metamodel is
idempotent, the **same bytes published under two nsURIs get the same content hash** (the blob is stored once), the
server serves the bytes back verbatim and a fresh `MetamodelRegistry` gains the metamodel from them, and the catalog is
**server-wide** — a second authenticated user with no project role reads it (contrast B(i)'s per-project READ gate), via
both the client and the kit gateway.

**Wired into the workbench:** `ShareActions.shareLocal` publishes to the catalog at share and `Checkouts.checkout`
fetches from it on checkout (§9.8), each falling back to B(i)'s per-project attachment when the server has no catalog —
so the RCP now prefers the de-duplicated store.

**Garbage collection.** `RepositoryService.collectCatalogGarbage()` reclaims catalog blobs no project references — a
metamodel is *referenced* when some project records its nsURI as its metamodel id (ADR 0008). It drops catalog entries
for unreferenced nsURIs and frees any content-addressed blob no surviving entry still points to, while keeping a blob a
live metamodel still shares (`InMemoryPersistenceProvider.retainCatalogMetamodels`). An operator maintenance operation,
idempotent, not a client call. `CatalogGarbageCollectionTest` proves it: an orphan metamodel is reclaimed, deleting a
project makes its metamodel reclaimable, and a blob shared (by content address) with a still-referenced metamodel
survives (only the orphan nsURI entry is dropped, no storage freed).

### 9.10 Remaining items (not yet started)

7. **Full dynamic-EPackage registration (likely won't-do).** With B(iii) (§9.7), B(i) (§9.8), and B(ii) (§9.9) covering
   self-contained export, per-project attachment, and the server-wide content-addressed catalog, what remains of #7 is
   EMFStore's general dynamic-EPackage registration UI. Vellum's metamodel story (ADR 0008, per-project metamodel id)
   differs; pursue only if editing arbitrary dynamic models becomes a goal.

Deliberately **not** recommended for this view: double-click-to-checkout (both products omit it; keep checkout explicit),
a Refresh button (programmatic refresh already covers session changes), and folding the admin console in wholesale
(keep administration in the operator surface).
