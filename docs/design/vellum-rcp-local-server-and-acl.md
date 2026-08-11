# Vellum Workbench — Drill-down: Local Server Controller (M3) & Project ACL Extension (M8)

- **Status:** M3 controller kit-tested; the **Start/Stop Local Vellum** RCP action is wired (authored, builds under `-Ptycho`). M8 ACL done.
- **Parent:** [vellum-rcp-application.md](vellum-rcp-application.md) (§7.7, §8, §9, §13)
- **Scope:** the two highest-risk milestones — the app-managed local server process, and the one server-side
  change the project-owner ACL UI requires.

---

## Part A — M3: Local Server Controller

### A.1 Responsibilities

Give a first-time user a "Local Vellum" repository with **no external setup**: launch `repository-server` as a
managed child OS process, wait until it is ready, register it as a server, and stop it cleanly on exit.

Grounded in the codebase:

- **Entry point:** `com.humanfactor.emf.repository.launch.ServerLauncher.main` — configured entirely from
  **environment variables** (`Config.of(ConfigSource.env())`), prints `Vellum node up — repository :<port> …`, and
  installs a JVM shutdown hook that calls `node.stop()`.
- **Readiness:** the repository port serves **unauthenticated** `GET /readyz` (readiness), `GET /healthz`
  (liveness), and `GET /metrics` — so the controller probes without logging in.

### A.2 Placement (preserves the ADR 0001 boundary)

`repository-rcp` must **not link** `repository-server`. The server ships as a **bundled distribution** (its jars +
deps under the bundle, or a sibling feature) and is launched **by classpath in a child JVM**, never OSGi-wired.

```mermaid
flowchart LR
  subgraph rcp["repository-rcp (OSGi)"]
    ui["Model Repositories view<br/>Start / Stop Local Vellum"]
    ctl["LocalServerController<br/>(com.vellum.workbench.core — no SWT)"]
    dist["bundled server distribution<br/>(jars, not OSGi-linked)"]
  end
  child["child JVM<br/>ServerLauncher.main<br/>repo :p / admin :a"]
  ui --> ctl
  ctl -->|"ProcessBuilder(java -cp dist MAIN, env)"| child
  ctl -->|"GET /readyz (poll)"| child
  ctl -. "reads" .- dist
```

### A.3 Controller API (pseudo-code)

```text
enum State { STOPPED, STARTING, RUNNING, STOPPING, FAILED }

record LocalServerConfig:
    provider       = "memory"          // or "local" for a persistent trial store
    users          = "admin:admin"     // memory-provider seed
    persistent     = false             // false → in-memory; true → H2 file under the workspace
    dataDir        = <workspace>/.vellum-local
    repoPort       = 0                 // 0 → pick a free ephemeral port
    adminPort      = 0
    startTimeout   = 30s
    stopGrace      = 10s

class LocalServerController:                       // core bundle, headless, unit-testable
    state:  State = STOPPED
    process: OS process handle
    serverUrl: URI

    start(cfg):
        if state in {STARTING, RUNNING}: return serverUrl
        repo  = cfg.repoPort  != 0 ? cfg.repoPort  : freePort()
        admin = cfg.adminPort != 0 ? cfg.adminPort : freePort()
        env = {
            VELLUM_REPOSITORY_PORT: repo,
            VELLUM_ADMIN_PORT:      admin,
            VELLUM_AUTH_PROVIDER:   cfg.provider,
            VELLUM_USERS:           cfg.users,
        }
        if cfg.persistent:
            env += { VELLUM_DB_URL: "jdbc:h2:file:" + cfg.dataDir + "/db" }   // fleet-mode persistence
        state = STARTING
        process = ProcessBuilder(javaExe(), "-cp", serverClasspath(), MAIN)
                     .withEnvironment(env)
                     .redirectOutputTo(logSink)      // stdout/stderr → Sync Trace / console
                     .start()
        watchForUnexpectedExit(process)              // exit before RUNNING → FAILED
        serverUrl = "http://localhost:" + repo
        if awaitReady(serverUrl + "/readyz", cfg.startTimeout):
            state = RUNNING
            return serverUrl                         // caller registers serverUrl as a ServerInfo
        else:
            stop(); state = FAILED
            throw LocalServerStartException(tail(logSink))

    stop():
        if state == STOPPED: return
        state = STOPPING
        process.destroy()                            // SIGTERM → shutdown hook → node.stop()
        if not process.waitFor(cfg.stopGrace):
            process.destroyForcibly()                // SIGKILL fallback
        state = STOPPED

    // ---- helpers ----
    freePort():   with ServerSocket(0) as s: return s.localPort   // bind 0, read, close (small TOCTOU window)
    awaitReady(url, timeout):
        deadline = now + timeout
        while now < deadline:
            if httpGet(url).status == 200: return true
            if not process.isAlive(): return false   // crashed during startup
            sleep(250ms)
        return false

    MAIN = "com.humanfactor.emf.repository.launch.ServerLauncher"
```

### A.4 Startup sequence

```mermaid
sequenceDiagram
  actor U as User
  participant V as Model Repositories view
  participant C as LocalServerController
  participant P as child JVM (ServerLauncher)
  U->>V: Start Local Vellum
  V->>C: start(config)
  C->>C: pick free ports (repo, admin)
  C->>P: ProcessBuilder(java -cp dist MAIN, env)
  activate P
  C->>C: state = STARTING
  loop until 200 or timeout
    C->>P: GET /readyz
    P-->>C: 503 (starting) / 200 (ready)
  end
  alt ready before timeout
    C-->>V: RUNNING + serverUrl
    V->>V: register "Local Vellum" (http://localhost:repo)
  else timeout / crash
    C->>P: destroy
    deactivate P
    C-->>V: FAILED + log tail
  end
```

### A.5 State machine (refined from parent §9)

```mermaid
stateDiagram-v2
  [*] --> STOPPED
  STOPPED --> STARTING: start()
  STARTING --> RUNNING: /readyz == 200
  STARTING --> FAILED: timeout / port in use / process exit
  RUNNING --> STOPPING: stop() / app exit
  RUNNING --> FAILED: process died (watcher)
  STOPPING --> STOPPED: exited (grace or force)
  FAILED --> STOPPED: acknowledge / retry
```

### A.6 Environment mapping

| Controller input | Env var (read by `ServerLauncher`) | Trial default |
|---|---|---|
| repo port | `VELLUM_REPOSITORY_PORT` | free ephemeral |
| admin port | `VELLUM_ADMIN_PORT` | free ephemeral |
| auth provider | `VELLUM_AUTH_PROVIDER` | `memory` |
| seed users | `VELLUM_USERS` | `admin:admin` |
| persistence | `VELLUM_DB_URL` (H2 file) | *unset* → in-memory |
| bind scope | — (server binds all; controller uses `localhost`) | loopback only |

> **Persistence modes.** *Ephemeral* (no `VELLUM_DB_URL`) is standalone in-memory — perfect for a throwaway
> demo; state is lost on stop. *Persistent* points `VELLUM_DB_URL` at an H2 file under the workspace so a trial
> survives restarts (fleet-mode code path, single node).

### A.7 Failure handling

| Failure | Detection | Response |
|---|---|---|
| Port already in use | `/readyz` never 200; process may exit | pick a different free port and retry once, else FAILED |
| Slow start | timeout elapses | FAILED + log tail; offer *Retry* / *Increase timeout* |
| Crash at startup | `process.isAlive() == false` during poll | FAILED + surface stderr in Sync Trace |
| Crash while RUNNING | exit watcher fires | mark FAILED; unregister server; notify user |
| Stuck on stop | `waitFor(grace)` expires | `destroyForcibly()` |
| Missing JRE / classpath | process fails to launch | FAILED with a clear "server distribution not found" message |

### A.8 Testing (M3)

- **Unit (headless):** `freePort`, env assembly, state transitions with a fake process.
- **Integration:** real `start()` against the bundled distribution → poll `/readyz` → `login(admin/admin)` →
  share/commit a tiny project → `stop()`; assert clean exit and (persistent mode) survival across restart.
- Reuse `repository-integration-tests` patterns (they already spawn/drive a server).

### A.9 Wiring (implemented)

The **Start Local Vellum** action is on the **Vellum** menu (a new `local` group above Connect), with a matching
**Stop Local Vellum**:

- **`ChildProcessServerLauncher`** (`com.vellum.workbench.app`) is the shipped `LocalServerLauncher` binding: it
  spawns a **child JVM** running `com.humanfactor.emf.repository.launch.ServerLauncher` — never linking
  `repository-server` into an OSGi bundle (ADR 0001). It picks a free repository + admin port, seeds
  `VELLUM_USERS=admin:admin`, and runs standalone/in-memory (plaintext). The controller polls the real
  `ReadinessProbe.httpReadyz()` (`GET /readyz`) to `RUNNING`. *(Verified against the real launcher: a child booted
  on the chosen port with `admin/admin` and `/readyz` returned `200`.)*
- **`StartLocalServerHandler`** runs the blocking `start()` in a background `Job`, then — on `RUNNING` — connects to
  the child (`RepositoryConnector.connect(host, port, tls=false, "admin", "admin")`) and publishes the
  `RepositorySession`, lighting up the views without the Connect dialog. **`StopLocalServerHandler`** stops it and
  clears the session; `WorkbenchAdvisor.preShutdown` stops it so the child JVM never outlives the workbench.
- **Server dist resolution:** `-Dvellum.server.dist=<dir of server jars | literal classpath>` (or
  `VELLUM_SERVER_DIST`), falling back to a `server/` directory beside the product install; a clear, actionable
  error otherwise — the "not found" message names the path it checked and notes that a **dev/PDE launch** (no
  packaged `<install>/server`) must point `-Dvellum.server.dist` at `repository-server`'s build output.
- **Diagnosability.** The launch wraps the actionable cause (e.g. "No Vellum server dist found …") inside a generic
  "failed to launch" exception, so the handler **unrolls the whole cause chain** into the error dialog instead of
  showing only the top message, and also records the failure in the workbench **`.log`**. The child JVM's combined
  stdout/stderr is captured to **`<workspace>/vellum-local-server.log`** (not discarded), and the
  "did not become ready" dialog points the user at that file — so a server that starts but never reaches `/readyz`
  (bad classpath, missing dependency, port bind) is diagnosable.
- **Dev launch.** A packaged product ships the dist at `<install>/server`, so the property is unnecessary there.
  A **development launch** (Run As → Eclipse Application) has no such directory, so the shared launch config
  `com.vellum.workbench.product/Vellum Workbench.launch` sets
  `-Dvellum.server.dist=${workspace_loc:/repository-server}/target/server-dist`. That directory is assembled by
  **plain Maven** during `repository-server`'s `package` phase (a `maven-dependency-plugin:copy-dependencies` for the
  runtime deps — `repository-core` + `slf4j-api`, since jetty is `provided` and h2/ldap are test-scoped — plus a
  `maven-resources-plugin` copy of the server's own jar), so an ordinary `mvn install` already produces it — no Tycho
  build, no separate step. The property is left out of the `.product` on purpose: a non-directory dist path is used
  verbatim as a classpath, so a stale dev path baked into the shipped product would break its `<install>/server`
  fallback.
- **Bundled dist (packaging).** The **product build assembles the dist automatically** so the shipped product needs
  no property: `com.vellum.workbench.feature` copies the minimal runtime — `repository-server` + `repository-core` +
  `slf4j-api` (jetty is `provided`; the child pins `VELLUM_HTTP_PROVIDER=jdk`, so no embedded Jetty is needed) — into
  `target/dist/server` via `maven-dependency-plugin`, and declares it a **product root file**
  (`root.folder.server` in the feature's `build.properties`), which the p2 director installs to `<install>/server/`
  — exactly where the launcher looks. A dev launch from Eclipse still sets `-Dvellum.server.dist`.
  *(Verified end-to-end: the assembled three-jar dist, launched with the child's env, boots to `/readyz`=200.)*

---

## Part B — M8: Project-scoped ACL Extension

### B.1 Problem

Today ACL administration is **operator-gated**: `AdminControlApi.grantRole` calls `requireOperator(sid)`. A
persona-#1 **project owner** must manage grants on *their own* project **without** being a server operator.

### B.2 Design

A project-scoped grant path on the **client-facing** service (`SecuredRepositoryService`), authorized by the
caller's **project role** via the existing `AuthorizationStrategy` — *not* the operator role. No new store, no new
role: reuse `AclStore` and `ADMIN ⊇ WRITER ⊇ READER`. Only the *gate* changes.

Change map (one edge per module, all additive):

```mermaid
flowchart TD
  A["repository-core<br/>AuthorizationStrategy: + revoke, + grantsFor (defaults)"]
  B["repository-core (security)<br/>AclAuthorizationStrategy: implement over AclStore"]
  C["repository-server<br/>SecuredRepositoryService: + listGrants/grantRole/revokeRole<br/>(gated on project role)"]
  D["repository-server (transport)<br/>RepositoryHttpServer: + /projects/{id}/acl routes"]
  E["repository-client<br/>RepositoryHttpClient: + list/grant/revoke project role"]
  F["repository-rcp<br/>Permissions dialog"]
  A --> B --> C --> D --> E --> F
```

### B.3 Authorization semantics

| Operation | Required on the project | Contrast: operator ACL (`AdminControlApi`) |
|---|---|---|
| list grants | `READ` (any project reader) | server-operator role |
| grant role | `ADMINISTER` (project ADMIN) | server-operator role |
| revoke role | `ADMINISTER` (project ADMIN) | server-operator role |

**Escalation is structurally impossible:** granting requires `ADMINISTER`, which a `WRITER`/`READER` lacks — so a
non-admin cannot grant themselves (or anyone) a higher role. The operator path is untouched and still available
for global administration.

### B.4 Pseudo-code

**Core seam (`AuthorizationStrategy`, additive defaults):**

```text
interface AuthorizationStrategy:
    authorize(session, projectId, action)                      // existing
    default grantOwner(projectId, username)                    // existing
    default grant(projectId, username, role)                   // existing
    default revoke(projectId, username):        throw Unsupported     // NEW
    default Map<user,Role> grantsFor(projectId): throw Unsupported    // NEW

class AclAuthorizationStrategy implements AuthorizationStrategy:      // over AclStore
    grant(p,u,r)      -> aclStore.put(p,u,r)
    revoke(p,u)       -> aclStore.remove(p,u)
    grantsFor(p)      -> aclStore.grantsFor(p)
```

**Server (`SecuredRepositoryService`, mirroring the existing `guard`ed methods):**

```text
listGrants(sid, projectId) -> Map<user,Role>:
    guard(sid, projectId, READ)
    return authorization.grantsFor(projectId)

grantRole(sid, projectId, targetUser, role):
    session = guard(sid, projectId, ADMINISTER)                 // project ADMIN, NOT operator
    reject if role == null
    if wouldLeaveNoAdmin(projectId, targetUser, role):         // demoting the last ADMIN
        throw LastAdminException
    authorization.grant(projectId, targetUser, role)
    audit("project-acl-grant", projectId, targetUser + "=" + role, actor=session.username)

revokeRole(sid, projectId, targetUser):
    session = guard(sid, projectId, ADMINISTER)
    if isLastAdmin(projectId, targetUser):
        throw LastAdminException                                // never lock a project out
    authorization.revoke(projectId, targetUser)
    audit("project-acl-revoke", projectId, targetUser, actor=session.username)

// invariant helpers
isLastAdmin(p, u):        grants = authorization.grantsFor(p); return grants[u]==ADMIN and count(grants, ADMIN)==1
wouldLeaveNoAdmin(p,u,r): return isLastAdmin(p,u) and r != ADMIN
```

**Transport (`RepositoryHttpServer.route`, mirroring `/admin/acl/*`):**

```text
if p[0]=="projects" and p[2]=="acl":                           // /projects/{id}/acl[...]
    sid = requireSession(ex); pid = p[1]
    GET  /projects/{id}/acl                       -> renderGrants(server.listGrants(sid, pid))
    POST /projects/{id}/acl/{user}/grant  {role}  -> server.grantRole(sid, pid, user, role); ok
    POST /projects/{id}/acl/{user}/revoke         -> server.revokeRole(sid, pid, user);      ok
```

**Client (`RepositoryHttpClient`):**

```text
listProjectGrants(projectId)          -> GET  /projects/{id}/acl                  -> Map<user,Role>
grantProjectRole(projectId,user,role) -> POST /projects/{id}/acl/{user}/grant {role}
revokeProjectRole(projectId,user)     -> POST /projects/{id}/acl/{user}/revoke
```

### B.5 Sequence — owner grants, escalation blocked, last-admin protected

```mermaid
sequenceDiagram
  actor O as Project owner (ADMIN)
  participant P as Permissions dialog
  participant C as RepositoryHttpClient
  participant S as SecuredRepositoryService
  participant Z as AuthorizationStrategy
  O->>P: open "Manage permissions"
  P->>C: listProjectGrants(pid)
  C->>S: GET /projects/pid/acl
  S->>Z: authorize(session, pid, READ)
  S->>Z: grantsFor(pid)
  Z-->>P: {owner=ADMIN, bob=READER}
  O->>P: set bob = WRITER → Apply
  P->>C: grantProjectRole(pid, bob, WRITER)
  C->>S: POST /projects/pid/acl/bob/grant {WRITER}
  S->>Z: authorize(session, pid, ADMINISTER)
  S->>Z: grant(pid, bob, WRITER)
  S-->>P: ok (audited)
  Note over S: a WRITER calling grant → authorize(ADMINISTER) fails (no escalation)
  Note over S: revoking/demoting the sole ADMIN → LastAdminException
```

### B.6 Wire contract

| Method | Path | Body | Result | Auth |
|---|---|---|---|---|
| GET | `/projects/{id}/acl` | — | `{ "grants": { "user": "ROLE", … } }` | project `READ` |
| POST | `/projects/{id}/acl/{user}/grant` | `{ "role": "WRITER" }` | `{ ok:true }` | project `ADMINISTER` |
| POST | `/projects/{id}/acl/{user}/revoke` | — | `{ ok:true }` | project `ADMINISTER` |

Errors: `401` (no session), `403` (`AccessDeniedException` — insufficient project role), `409`
(`LastAdminException`), `400` (unknown role).

### B.7 Invariants & compatibility

- **No lockout:** a project always retains ≥1 `ADMIN` (`LastAdminException` guards revoke and demotion).
- **No escalation:** grant/revoke require `ADMINISTER`; lower roles cannot self-elevate.
- **Owner seeding unchanged:** `share` still calls `grantOwner` → the sharer is the first `ADMIN`.
- **Operator path unchanged:** `AdminControlApi` operator ACL remains for global admin; both write the same
  `AclStore`, so grants are consistent whichever path sets them.
- **Boundary rules:** additions stay within the existing tiers (`AuthorizationStrategy`/`AclStore` in core
  `security`, `AclAuthorizationStrategy` neutral, `SecuredRepositoryService` in server) — no ArchUnit change.

### B.8 Testing (M8)

- **Unit:** `AclAuthorizationStrategy.revoke/grantsFor`; the last-admin invariant.
- **Server:** `SecuredRepositoryService` — READ lists, ADMINISTER grants/revokes, a `WRITER` is `403`, last-admin
  revoke/demote is `409`.
- **Integration (`repository-integration-tests`):** two clients — owner grants a second user `WRITER`; the second
  user can now commit; owner revokes; commit is then denied. End-to-end over the HTTP transport.
- **UI:** Permissions dialog lists/edits grants and surfaces `403`/`409` as friendly messages.

### B.9 Feeds the plan

M8 order: **(1)** core seam + `AclAuthorizationStrategy` → **(2)** `SecuredRepositoryService` methods + tests →
**(3)** transport routes → **(4)** client SDK → **(5)** Permissions dialog. Steps 1–4 are pure server/SDK and can
land (green in `repository-integration-tests`) before any RCP UI exists.
