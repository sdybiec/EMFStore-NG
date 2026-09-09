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
            env += { VELLUM_DB_URL: "jdbc:h2:file:" + cfg.dataDir + "/db;WRITE_DELAY=0" }  // see below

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

> **`WRITE_DELAY=0` is not optional, and is not H2's default.** Measured by sending `SIGKILL` to a JVM
> mid-commit: at H2's default write delay a run that had acknowledged **3,103,824** commits recovered
> **3,052,335** of them, losing **51,489** — roughly the last quarter-second of acknowledged work — and a
> short run that had acknowledged 630 commits reopened as *"this database is empty"*. The same test at
> `WRITE_DELAY=0` lost nothing across three runs. It costs about 19x in raw commit rate.
>
> The mismatch is what makes this worth spelling out in the pseudocode rather than leaving to whoever writes
> the launcher: this client fsyncs its pending log per record and the suite carries a whole power-cut torture
> axis for the client half. A server that acknowledges a commit and then discards it on a hard stop undoes
> that work from the other end, and nothing in the client can detect or repair it.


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
| persistence | `VELLUM_DB_URL` (H2 file) | H2 file under the workspace (durable) |
| bind scope | — (server binds all; controller uses `localhost`) | loopback only |

> **Persistence modes.** *Persistent* (the trial default) points `VELLUM_DB_URL` at an H2 file under the workspace
> (`serverDataDir()`), so the trial server's projects **and** their ACL grants survive a restart — a project
> checked out in one session stays committable in the next (fleet-mode code path, single node). *Ephemeral* (no
> `VELLUM_DB_URL`) is standalone in-memory and loses all state on stop; the launcher falls back to it only when a
> durable database can't be provisioned. Earlier builds defaulted to ephemeral, which surfaced as a commit denied
> with "may not WRITE" after a restart (the fresh server had forgotten the owner grant).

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

- **`ChildProcessLauncher`** (`repository-clientkit`) is the shipped `LocalServerLauncher` binding: it spawns a
  **child JVM** running `com.humanfactor.emf.repository.launch.ServerLauncher` — never linking `repository-server`
  into an OSGi bundle (ADR 0001; the main class is a string and the dist a launch resource, which is what lets this
  live in the kit). It picks a free repository + admin port, seeds `VELLUM_USERS=admin:admin`, and persists to a
  per-workspace H2 file. The controller polls the real `ReadinessProbe.httpReadyz()` (`GET /readyz`) to `RUNNING`.
  `ChildProcessServerLauncher` (`com.vellum.workbench.app`) is now a thin adapter that answers the three
  host-dependent questions — `ChildProcessSettings`: the preferences, `Platform`'s instance/install locations, and
  publishing the admin endpoint into `OperatorEndpoints`.
  - **Why it moved.** It was the only production implementation of the seam, in a bundle `repository-rcp` declares
    only under the `tycho` profile, so the default build compiled none of it and its own tests
    (`ServerDistResolutionTest`) sat in the same profile-gated place. The seam was thoroughly tested against a fake
    launcher and the one thing that actually starts a server was neither built nor run.
  - *(Verified in the default build: `LocalServerChildProcessTest` spawns a real child with the real launcher,
    drives the real controller to `RUNNING`, logs in as `admin/admin`, and asserts the run-record — the case a fake
    cannot stand in for, because everything it proves is about the parts a fake replaces.)*
- **`StartLocalServerHandler`** runs the blocking `start()` in a background `Job`, then — on `RUNNING` — connects to
  the child (`RepositoryConnector.connect(host, port, tls=false, "admin", "admin")`) and publishes the
  `RepositorySession`, lighting up the views without the Connect dialog. **`StopLocalServerHandler`** stops it and
  clears the session; `WorkbenchAdvisor.preShutdown` stops it so the child JVM never outlives the workbench.
- **Server dist resolution:** `-Dvellum.server.dist=<dir of server jars | literal classpath>` (or
  `VELLUM_SERVER_DIST`), falling back to a `server/` directory beside the product install; a clear, actionable
  error otherwise — the "not found" message names the path it checked and notes that a **dev/PDE launch** (no
  packaged `<install>/server`) must point `-Dvellum.server.dist` at `repository-server`'s build output. A directory
  that resolves but lacks the server jar is the classic dev misconfiguration — the property pointed **one directory
  off**, at `repository-server/target` or `.../target/classes` (compiled classes, no jars) instead of the assembled
  `.../target/server-dist`. The launcher **self-heals** that case, recovering to a `server-dist` found as a child of
  or sibling to the configured directory; only when no nearby `server-dist` exists does it fail, and then the message
  says the directory holds compiled classes rather than the launchable dist and names `target/server-dist` explicitly.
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
  build, no separate step. The property is left out of the `.product` on purpose so the shipped product resolves its
  bundled `<install>/server` dist rather than a dev path baked into the product.
- **Bundled dist (packaging).** The **product build assembles the dist automatically** so the shipped product needs
  no property: `com.vellum.workbench.feature` copies the minimal runtime — `repository-server` + `repository-core` +
  `slf4j-api` (jetty is `provided`; the child pins `VELLUM_HTTP_PROVIDER=jdk`, so no embedded Jetty is needed) — into
  `target/dist/server` via `maven-dependency-plugin`, and declares it a **product root file**
  (`root.folder.server` in the feature's `build.properties`), which the p2 director installs to `<install>/server/`
  — exactly where the launcher looks. A dev launch from Eclipse still sets `-Dvellum.server.dist`.
  *(Verified end-to-end: the assembled three-jar dist, launched with the child's env, boots to `/readyz`=200.)*

### A.10 Orphan detection & reaping (pidfile / port-lock) — *spec, not yet built*

#### A.10.1 Problem

The workbench owns the child JVM through an in-memory `ServerHandle` and tears it down on the orderly path
(`WorkbenchAdvisor.preShutdown` → `LocalServer.stopIfRunning`) and, as a backstop, from a **JVM shutdown hook**.
Neither survives an **uncatchable kill** (SIGKILL, OOM-killer, power loss) or a workbench crash: the child keeps
running, holding its ports and (persistent mode) its H2 file. The **next** workbench session has no handle to it —
`freePort()` just picks fresh ports and spawns a *second* server, so orphans accumulate silently. We need a durable,
on-disk record of the launched server so a later session can find the prior one and **reap** it (or **adopt** it)
instead of leaking it.

This is a per-workspace concern: the record lives in the Eclipse **instance area** (workspace), and Eclipse's
workspace `.lock` already forbids two workbenches on the same workspace — so exactly one live owner exists per
record, and "orphan" means precisely *"the previous session for this workspace exited without stopping its server."*

#### A.10.2 The run-record (the "pidfile")

A single JSON file written next to the existing server log, `<workspace>/vellum-local-server.pid`:

```json
{
  "schema": 1,
  "pid": 48213,
  "repositoryPort": 52731,
  "adminPort": 52732,
  "baseUri": "http://localhost:52731",
  "token": "5f0e…-…-…",            // random per launch; ties the record to *this* child (see A.10.3)
  "startedAtEpochMillis": 1765400000000,
  "persistent": false               // mirrors whether VELLUM_DB_URL was set (drives the default policy, A.10.4)
}
```

Lifecycle, mirroring the process exactly:

- **Written** by `ChildProcessServerLauncher.launch(...)` immediately after `builder.start()`, when `process.pid()`
  and both ports are known. **Atomic**: write to `…​.pid.tmp` then `Files.move(…, ATOMIC_MOVE, REPLACE_EXISTING)`,
  so a reader never sees a half-written file. Best-effort like the log — an unwritable instance area disables
  reaping for the session (logged once) rather than failing the launch.
- **Deleted** on every clean teardown: `ProcessServerHandle.stop()`, `LocalServer.stopIfRunning()`, and the shutdown
  hook. So a record present at startup *is* the orphan signal.

The record is the "port-lock": it names the port this workspace's server owns, so a later session can reconnect to
or reap it rather than guessing. (Ports stay ephemeral — we don't pin them; the record is what makes them findable.)

#### A.10.3 Identity & liveness — never kill the wrong process

A bare PID is unsafe: the OS recycles PIDs, so a recorded pid may now name an unrelated process. Reaping requires a
**two-factor** match before any `destroy()`:

1. **Liveness** — `ProcessHandle.of(pid)` present and `isAlive()`.
2. **Identity** — at least one of, strongest first:
   - **Token match** *(A.10.10, needs a tiny server change)* — the child was launched with `VELLUM_INSTANCE_TOKEN`
     = the record's `token` and echoes it from `/readyz` (or `/whoami`); the running server returns *our* token.
     This is definitive and is the recommended target.
   - **Command-line match** — `ProcessHandle.info().commandLine()` contains `SERVER_MAIN`
     (`com.humanfactor.emf.repository.launch.ServerLauncher`). Available without a server change, but the JDK may
     withhold `commandLine()` for processes the user doesn't own.
   - **Endpoint identity** — `GET http://localhost:<repositoryPort>/readyz` returns `200`, i.e. *a* Vellum server is
     answering on the recorded port. Confirms "a Vellum is there," not "it is ours" — hence pair it with (1).

If liveness holds but identity fails on all counts, treat the record as **stale**: delete it, **do not** kill
anything.

#### A.10.4 Reconciliation policy

Run **once at `WorkbenchAdvisor.postStartup`** (so cleanup happens even if the user never clicks Start), and again
defensively in `StartLocalServerHandler` before `markStarting()`.

| Record | PID alive | Identity confirmed | Action |
|---|---|---|---|
| absent | — | — | nothing — normal Start path when asked |
| present | no | — | **STALE** → delete record |
| present | yes | no | **STALE** → delete record (do *not* kill — PID recycled) |
| present | yes | yes, `persistent=false` | **REAP** (default): `destroy` the child, delete record, start clean |
| present | yes | yes, `persistent=true` | **ADOPT** (default): reconnect to it instead of relaunching |

Rationale for the split default: an **ephemeral** server holds no durable state, so reaping loses nothing and keeps
each session deterministic; a **persistent** (H2-file) server *does* hold state, so adopting avoids an unnecessary
relaunch and keeps serving the same data. Both defaults are overridable by a preference, and either can be gated
behind a prompt (A.10.12, decision 3).

#### A.10.5 Reap & adopt mechanics

Both need a handle to a process we did **not** spawn — `ProcessHandle`, not `Process`:

```java
// REAP
ProcessHandle.of(pid).ifPresent(h -> {
    h.destroy();
    try { h.onExit().get(5, SECONDS); }          // graceful window (mirrors ProcessServerHandle.stop)
    catch (TimeoutException|…): h.destroyForcibly();
});
registry.delete(recordPath);

// ADOPT — reconnect without relaunching
ServerHandle adopted = new AdoptedServerHandle(ProcessHandle.of(pid).orElseThrow(), record.baseUri());
LocalServer.adopt(controllerAround(adopted, ServerInfo.from(record)));   // now Stop/preShutdown/hook own it again
```

Two small seam additions make adoption first-class and keep it testable:

- `ServerHandle` gains `OptionalLong pid()` (in-process dev handle → empty; `ProcessServerHandle` → the child pid),
  so the launcher can record it and `AdoptedServerHandle` can wrap a `ProcessHandle` (`stop()` → `destroy`/
  `destroyForcibly`, `isAlive()` → `ProcessHandle.isAlive`).
- `LocalServerController` gains `adopt(ServerHandle, ServerInfo)` that enters `RUNNING` around an already-live
  process (skipping launch + readiness), the counterpart of `start()`. `LocalServer.set(...)` already installs the
  shutdown hook, so an adopted server is protected identically.

#### A.10.6 Placement (ADR 0001 preserved)

- **Kit (`repository-clientkit`, headless-tested):** `LocalServerRecord` (the fields above), `LocalServerRegistry`
  (`write`/`read`→`Optional`/`delete` over a `Path`, atomic), and a pure `OrphanPolicy.reconcile(record, LongPredicate
  pidAlive, Predicate<URI> vellumIdentity) → Reconciliation{ADOPT|REAP|STALE, record}`. No process, socket, or
  Eclipse types — just the decision table (A.10.4) over injected oracles, so it is unit-tested with fakes exactly
  like the other M-tier view-models.
- **App (`com.vellum.workbench.app`):** `ChildProcessServerLauncher` writes/deletes the record and stamps
  `VELLUM_INSTANCE_TOKEN`; a new `LocalServerReaper` supplies the real oracles (`ProcessHandle::isAlive`, a `/readyz`
  probe reusing `ReadinessProbe.httpReadyz`) and performs the chosen `destroy`/adopt. The server is still only ever
  launched as a child JVM — no `repository-server` OSGi linkage.

#### A.10.7 Startup sequence

```mermaid
sequenceDiagram
  participant WB as WorkbenchAdvisor.postStartup
  participant R as LocalServerReaper (app)
  participant P as OrphanPolicy (kit)
  participant OS as ProcessHandle / :port
  WB->>R: reconcile()
  R->>R: registry.read(<workspace>/vellum-local-server.pid)
  alt no record
    R-->>WB: nothing to do
  else record present
    R->>OS: pid alive? + identity (token / cmdline / readyz)
    R->>P: reconcile(record, aliveOracle, identityOracle)
    alt STALE
      P-->>R: delete
      R->>R: registry.delete()
    else REAP (ephemeral)
      P-->>R: reap
      R->>OS: destroy → (5s) → destroyForcibly
      R->>R: registry.delete()
    else ADOPT (persistent)
      P-->>R: adopt
      R->>OS: wrap ProcessHandle as AdoptedServerHandle
      R->>WB: LocalServer.adopt(...) + reconnect session
    end
  end
```

#### A.10.8 Edge cases & failure handling

| Situation | Response |
|---|---|
| Instance area unwritable | Skip the record (like the log); reaping disabled this session; log once. |
| PID recycled to an unrelated process | Identity fails → **STALE**, delete record, never kill. |
| A *different* Vellum answers on the recorded port (token mismatch) | Not ours → delete our stale record, leave that process alone. |
| Record present but `pid()` empty (in-process dev handle) | Reaping not applicable; delete record. |
| Two rapid startups | One workbench per workspace (Eclipse `.lock`) — no contention. |
| Reap `destroy` ignored | 5 s grace then `destroyForcibly` (same policy as `ProcessServerHandle.stop`). |
| `freePort()` TOCTOU (child fails to bind the just-freed port) | Existing A.7 handling (FAILED + retry-once); orthogonal to reaping. |

#### A.10.9 Optional hardening — server-authored record + token endpoint

Stronger, at the cost of a small `repository-server` change (still no OSGi linkage): have the **server** write the
record itself once it is listening (it authoritatively knows it is up and on which port) and expose the
`VELLUM_INSTANCE_TOKEN` from `/readyz`. The workbench then reads a server-truthful record and gets the definitive
token match of A.10.3. Recommended as a follow-up; the workbench-authored v1 above needs no server change.

#### A.10.10 Testing

- **Kit unit:** `LocalServerRegistry` round-trip (write→read all fields; a failed write leaves no partial file;
  `delete` idempotent). `OrphanPolicy.reconcile` across the full A.10.4 table with fake `pidAlive` / `vellumIdentity`
  oracles (present/absent × alive/dead × identified/not × ephemeral/persistent).
- **Integration (`repository-integration-tests`):** launch a real child, drop the owning `Process` reference without
  stopping (simulating a crash) so the record persists, then run the reaper with real `ProcessHandle` — assert the
  orphan is killed and the record deleted; and a dead-PID record is deleted with **no** kill.

#### A.10.11 Decisions (resolved)

1. **Default policy — ephemeral REAP / persistent ADOPT** (A.10.4 as written). Ephemeral servers are killed and
   restarted clean; persistent (H2-file) servers are reconnected to preserve their state.
2. **v1 identity — PID + command-line + `/readyz`, no `repository-server` change.** The `/readyz` **token echo**
   (A.10.9) is deferred as a follow-up hardening; `VELLUM_INSTANCE_TOKEN` is still written to the record and passed
   to the child now, so the endpoint can start honouring it later without a record-format change.
3. **Silent at startup.** Reconcile quietly in `postStartup` and record the outcome in the workbench `.log`; no
   launch-time dialog. (A prompt can be added later behind a preference.)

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
