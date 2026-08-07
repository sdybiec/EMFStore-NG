# Specification — Vellum Offline Client

**Status:** draft / spec · **Scope:** the client-side offline workspace that manages
project spaces, server connections, user sessions, offline project data, and the folder
overlay for a Vellum model repository.
**Grounded in:** the existing `client/` Core SDK (`ProjectSpace`,
`SynchronizationController`, `DurablePendingLog`), the reserved structure metamodel
([reserved-structure-metamodel.md](reserved-structure-metamodel.md)), and the sync
protocols (spec §7).
**Related:** spec §3.1/§3.2 (client tiers), §4.1 (model & id), §7 (sync), §8/§9
(conflict/merge), §14.2 (client durability), §14.7 (session lifecycle).

> **Conventions in this document.** `reused` = a type that already exists in the codebase
> and is depended on unchanged. `NEW` = a type this spec introduces. No production code
> appears here — only pseudo-code where an algorithm needs pinning down. Every diagram is
> Mermaid.

---

## Table of Contents

1. [Purpose & Scope](#1-purpose--scope)
2. [Terminology](#2-terminology)
3. [Architecture Overview](#3-architecture-overview)
4. [Domain Model — Core Concepts](#4-domain-model--core-concepts)
5. [Local Persistence — the Managed Store](#5-local-persistence--the-managed-store)
6. [Workspace Directory — the Folder Overlay](#6-workspace-directory--the-folder-overlay)
7. [Offline Editing & Synchronization](#7-offline-editing--synchronization)
8. [Versioning, History & Conflict/Merge](#8-versioning-history--conflictmerge)
9. [Import / Export](#9-import--export)
10. [Near-Real-Time Synchronization (later phase)](#10-near-real-time-synchronization-later-phase)
11. [Workspace SDK (facade)](#11-workspace-sdk-facade)
12. [CLI Surface](#12-cli-surface)
13. [Security & Credentials](#13-security--credentials)
14. [Non-Functional Requirements](#14-non-functional-requirements)
15. [Extension Points (SPIs)](#15-extension-points-spis)
16. [Implementation Plan](#16-implementation-plan)

---

## 1. Purpose & Scope

The Vellum Offline Client is the **local, client-side environment** that lets a developer
work against a Vellum model repository without a live connection: it holds local copies of
projects, records edits as operations, tracks change history, and reconciles with a remote
server on reconnect.

Today the codebase has a per-project Core SDK (`ProjectSpace` + `SynchronizationController`)
but **no aggregating workspace**: nothing names or persists the set of checked-out projects,
the servers they came from, or the sessions used to reach them. This spec fills that gap.

### 1.1 In scope

- A **Workspace** aggregate over one or more `ProjectSpace`s.
- **Server Info** and client-side **User Session** management, with a credential store.
- A **Workspace Locator** that initializes, retrieves, and persists workspace state on the
  local file system as a **managed opaque store**.
- Surfacing the **Workspace Directory** (folder overlay) for naming, organizing and finding
  models within a project.
- **Offline editing**: share / checkout / commit / update / sync over the existing protocols.
- **Change tracking & versioning**, including time-travel to any stored version and diffs.
- **Import / Export** of workspace state.
- The **Workspace SDK** facade and the **extended `Cli`** command surface over it.

### 1.2 Non-goals (v1)

- **Near-real-time collaboration** is specified only as a phased extension (§10); the seam
  (`RealtimeSynchronizer`) already exists.
- **Browser / server-hosted editing** (Tier B) — offline is a Tier A property (spec §3.2).
- A graphical UI — the RCP/desktop frontend consumes this SDK but is out of scope here.
- **Per-folder ACLs** and **per-model history** — deferred (see reserved-structure note).

### 1.3 Design principles

1. **Aggregate, don't reinvent.** The workspace is a thin durable container over the proven
   Core SDK; sync, merge, conflict and change-recording are reused verbatim.
2. **Identity is immutable; names are metadata.** `ModelElementId` (UUID, offline-assignable)
   is canonical; folder paths and labels are mutable and never break references.
3. **The directory rides the operation algebra.** Folders/models are ordinary versioned
   elements (reserved structure metamodel), so organizing is diffable, mergeable, offline.
4. **Managed store, not hand-edited files.** The client owns the on-disk format; developers
   interact through SDK/CLI, never by editing the store.
5. **Crash-safe by construction.** Every uncommitted edit is durable before it is acknowledged.

---

## 2. Terminology

| Term | Meaning |
|------|---------|
| **Workspace** *(NEW)* | The top-level local container: project spaces + server infos + user sessions + directory state. |
| **Project Space** *(reused: `ProjectSpace`)* | Local copy of one project: model state, base version, pending operations. |
| **Server Info** *(NEW: `ServerInfo`)* | Connection metadata for a remote server (host, port, protocol, repo). |
| **User Session** *(NEW: `UserSession`)* | Client-side binding of a user + credentials + live `SessionId` to a `ServerInfo`. |
| **Workspace Locator** *(NEW: `WorkspaceLocator`)* | Component that initializes, loads, and persists the workspace on disk. |
| **Workspace Directory** *(reused: reserved structure)* | Folder overlay (`ProjectStructure`/`Folder`/`Model`) naming & organizing models in a project. |
| **Managed Store** *(NEW)* | The opaque on-disk area holding all workspace state. |
| **Pending log** *(reused: `DurablePendingLog`)* | Append-only, crash-consistent log of uncommitted operations. |
| **Base version** *(reused: `VersionId`)* | The last server version a project space is known to sit on. |

---

## 3. Architecture Overview

The offline client adds one layer — the **Workspace layer** — above the existing Core SDK,
and a **managed store** beneath it. Nothing in the Core SDK, sync, or server changes.

```mermaid
graph TB
    subgraph Surfaces["Surfaces"]
      CLI["Extended Cli (§12)"]
      SDKUSER["Programmatic callers / IDE frontend"]
    end

    subgraph WL["Workspace Layer — NEW"]
      WS["Workspace<br/>(aggregate root)"]
      LOC["WorkspaceLocator<br/>(init / open / persist / recover)"]
      SI["ServerInfo registry"]
      US["UserSession registry"]
      DIR["Directory facade<br/>(over reserved structure)"]
      CRED["CredentialStore SPI"]
    end

    subgraph Core["Client Core SDK — reused"]
      PS["ProjectSpace"]
      SYNC["SynchronizationController"]
      REC["ChangeRecorder / ApiChangeRecorder"]
      MRG["Merger + HeadlessMergePolicy"]
      DPL["DurablePendingLog + Header"]
    end

    subgraph Store["Managed Store — NEW (opaque, on disk)"]
      REG["workspace registry"]
      PSTATE["per-ProjectSpace state<br/>(pending log, header, materialized snapshot)"]
      SECRETS["secrets (keychain / encrypted file)"]
    end

    RE["RepositoryEndpoint<br/>(RepositoryHttpClient / RemoteRepositoryService)"]
    SRV["Remote Vellum server"]

    CLI --> WS
    SDKUSER --> WS
    WS --> LOC
    WS --> SI
    WS --> US
    WS --> DIR
    US --> CRED
    WS --> PS
    PS --> REC
    WS --> SYNC
    SYNC --> MRG
    PS --> DPL
    LOC --> Store
    CRED --> SECRETS
    SYNC --> RE --> SRV
    DIR --> PS
```

**Reading the diagram.** The `Workspace` owns the registries and the locator; it delegates
all model work to `ProjectSpace`/`SynchronizationController`. The `WorkspaceLocator` is the
only component that touches the managed store. The `RepositoryEndpoint` is the sole path to
the server, so the same workspace code runs against in-process, HTTP, or Hessian bindings.

---

## 4. Domain Model — Core Concepts

Five concepts make up the workspace. `ProjectSpace` is reused; the other four are new
aggregation/registry types.

```mermaid
classDiagram
    class Workspace {
        <<NEW, aggregate root>>
        +String workspaceId
        +open(ProjectSpaceHandle) ProjectSpace
        +projectSpaces() List
        +servers() List~ServerInfo~
        +sessions() List~UserSession~
    }
    class ProjectSpaceHandle {
        <<NEW>>
        +ProjectId projectId
        +String localName
        +ServerRef origin
        +VersionId baseVersion
        +Path stateDir
    }
    class ProjectSpace {
        <<reused>>
        +Project project
        +VersionId baseVersion
        +List~AbstractOperation~ pending
        +DurablePendingLog log
    }
    class ServerInfo {
        <<NEW>>
        +String id
        +String host
        +int port
        +Protocol protocol
        +String repository
        +endpoint() RepositoryEndpoint
    }
    class UserSession {
        <<NEW>>
        +String id
        +ServerRef server
        +String username
        +SessionId session
        +Instant expiresAt
        +isActive() boolean
    }
    class WorkspaceLocator {
        <<NEW>>
        +locate() Workspace
        +persist(Workspace) void
        +recover() Workspace
    }
    class DirectoryFacade {
        <<NEW, over reserved structure>>
        +tree(ProjectSpace) DirNode
        +resolve(path) ModelElementId
        +create/rename/move/delete/search(...)
    }

    Workspace "1" o-- "*" ProjectSpaceHandle : tracks
    ProjectSpaceHandle "1" --> "1" ProjectSpace : materializes
    Workspace "1" o-- "*" ServerInfo : registers
    Workspace "1" o-- "*" UserSession : registers
    UserSession "*" --> "1" ServerInfo : authenticates against
    ProjectSpaceHandle "*" --> "1" ServerInfo : origin
    Workspace "1" --> "1" WorkspaceLocator : persisted by
    DirectoryFacade "1" --> "1" ProjectSpace : reads/edits structure of
```

### 4.1 Workspace *(NEW)*

The aggregate root. Holds:

- a set of **`ProjectSpaceHandle`s** — durable descriptors of checked-out projects (id, local
  name, origin server, base version, on-disk state dir). A handle is *materialized* on demand
  into a live `ProjectSpace` (lazy load — see §5.3).
- a **`ServerInfo`** registry and a **`UserSession`** registry.

The `Workspace` never talks to the server directly; it constructs a `SynchronizationController`
per project from the handle's origin `ServerInfo` and the matching `UserSession`.

### 4.2 ProjectSpace *(reused)*

Unchanged. Local project state, base version, pending operations, durable pending log, commit
token. The workspace layer only adds the **materialized-state persistence** that the Core SDK
lacks today (§5.2).

### 4.3 ServerInfo *(NEW)*

Immutable connection descriptor. `endpoint()` builds the right `RepositoryEndpoint`:

```
ServerInfo.endpoint():
    switch protocol:
        HTTPS   -> RepositoryHttpClient.https(uri(), tlsContext)
        HESSIAN -> RemoteRepositoryService.of(uri())
        IN_PROCESS -> the shared in-JVM RepositoryService   // tests / embedded
```

`ServerInfo` carries **no secret** — credentials live in the `UserSession` / credential store.

### 4.4 UserSession *(NEW)*

Client-side session record. Binds a `username` + a **live `SessionId`** to a `ServerInfo`,
plus an `expiresAt`. Obtaining/refreshing it:

```
UserSession.login(server, credentials):
    endpoint = server.endpoint()
    sessionId = endpoint.login(credentials.user, credentials.password)   // reused HTTP login
    return UserSession(server, credentials.user, sessionId, now + ttl)
```

Offline tolerance: an expired session **does not block local editing**; it is re-established
lazily at the next sync (§7.4). Credentials may be persisted (opt-in) so re-login is silent.

### 4.5 WorkspaceLocator *(NEW)*

The one component that reads/writes the managed store (§5). Responsibilities: `locate()`
(open the workspace at a known root, creating it if absent), `persist()` (flush registries),
`recover()` (rebuild after a crash). It is the client analog of the server's persistence seam.

### 4.6 Workspace Directory *(reused: reserved structure)*

Not a new model — the folder overlay is the reserved `ProjectStructure`/`Folder`/`Model`
metamodel already in the repo. The workspace exposes a **`DirectoryFacade`** over it (§6).

---

## 5. Local Persistence — the Managed Store

The store is **opaque and client-owned**. Developers never hand-edit it.

### 5.1 On-disk layout

```mermaid
graph TB
    ROOT["~/.vellum/  (workspace root)"]
    ROOT --> WSJSON["workspace.json<br/>(registry: handles, servers, sessions-sans-secrets)"]
    ROOT --> SECRETS["secrets/  (encrypted-file fallback only)"]
    ROOT --> PROJECTS["projects/"]
    PROJECTS --> P1["&lt;projectId-1&gt;/"]
    PROJECTS --> P2["&lt;projectId-2&gt;/"]
    P1 --> HDR["header  (projectId, baseVersion, commitToken)"]
    P1 --> LOG["pending.log  (append-only ops, WireCodec binary)"]
    P1 --> SNAP["state.snap  (materialized Project snapshot)"]
    P1 --> META["meta.json  (localName, origin serverId)"]
```

- `workspace.json` — the registry. Contains `ProjectSpaceHandle`s, `ServerInfo`s, and
  `UserSession`s **with secrets stripped** (only username + non-secret session metadata).
- `projects/<id>/header` + `pending.log` — **reused** `Header` + `DurablePendingLog`.
- `projects/<id>/state.snap` — **NEW**: the materialized `Project` state (§5.2).
- `secrets/` — only used by the encrypted-file credential fallback (§13); with the OS keychain
  it is absent.

### 5.2 Materialized-state persistence *(NEW — the key gap)*

Today `ProjectSpace.recover(dir, baseState)` replays the pending log onto a **caller-supplied**
base state — the client must re-fetch it. Offline, there may be no server. So the workspace
persists a **materialized snapshot** of the project at the current base version:

- `Project` and `InMemoryModelElement` are already `Serializable`; `state.snap` is
  `Snapshot.of(project)` written on checkout and after each successful commit/update.
- On open, recovery = load `state.snap` as base, then replay `pending.log` on top — no server
  needed. This makes the workspace **fully openable offline**.

```
persistProjectSpace(handle, ps):
    Header.write(handle.stateDir, ps.projectId, ps.baseVersion, ps.commitToken)
    // pending.log is already durable via DurablePendingLog (append-on-record)
    if baseChanged:  write state.snap = Snapshot.of(ps.project.copy())
```

### 5.3 Open / recover flow

```mermaid
flowchart TD
    A["locate(root)"] --> B{"workspace.json<br/>exists?"}
    B -- no --> C["init empty Workspace<br/>persist()"]
    B -- yes --> D["load registries<br/>(handles, servers, sessions)"]
    D --> E["Workspace ready<br/>(project spaces lazy)"]
    E --> F["open(handle) requested"]
    F --> G{"state.snap<br/>present?"}
    G -- yes --> H["base = load(state.snap)"]
    G -- no --> I["base = endpoint.checkout(projectId)<br/>(requires connection)"]
    H --> J["ps = ProjectSpace.recover(stateDir, base)<br/>replay pending.log"]
    I --> J
    J --> K["install ApiChangeRecorder<br/>enableDurability(stateDir)"]
    K --> L["live ProjectSpace"]
```

**Torn-write safety** is inherited: `DurablePendingLog.readAll()` drops a torn trailing
record; `Header` is a small atomic sidecar; `state.snap` is written to a temp file then
atomically renamed. A crash never yields a half-open workspace.

---

## 6. Workspace Directory — the Folder Overlay

The directory is the reserved structure metamodel (see
[reserved-structure-metamodel.md](reserved-structure-metamodel.md)). This spec adds only the
**offline-client facade and surface**; the model, operations, conflict behavior and
serialization already exist and are validated.

### 6.1 Node model

```mermaid
graph TB
    ROOT["ProjectStructure<br/>(structure:root — well-known id)"]
    ROOT --> F1["Folder 'Fiction'"]
    ROOT --> F2["Folder 'Reference'"]
    F1 --> M1["Model 'Grimm'<br/>root → domainRootId"]
    F1 --> C1["Folder 'Classics'"]
    C1 --> M2["Model 'Andersen'<br/>root → domainRootId"]
    F2 --> M3["Model 'Atlas'<br/>root → domainRootId"]
```

- `ProjectStructure` — the single root folder, at the **derivable** id
  `ModelElementId.fromString("structure:root")`, so any client finds it with no lookup.
- `Folder` — organizational node; `name` mutable, `contents`/`container` form the tree.
- `Model` — a named leaf whose `root` **cross-references** (not contains) a domain root
  element. Renaming/moving a `Model` never touches the domain tree.

### 6.2 Path ⇄ id addressing

A folder **path** (`Fiction/Classics/Andersen`) is a convenience over immutable ids:

```
resolve(ps, path):
    node = STRUCTURE_ROOT
    for segment in path.split("/"):
        node = child of node where child.name == segment   // sibling-unique (§6.4)
        if none: return NOT_FOUND
    return node.id     // a ModelElementId — the stable handle

pathOf(ps, id):   // reverse: walk container links up to root, join names
```

References and edits always use the `ModelElementId`; the path is recomputed on demand. This
is the "id canonical, path metadata" rule made concrete.

### 6.3 Operations (all ordinary versioned operations)

The facade emits the operations the reserved-structure note already defines — so create /
rename / move / delete are offline-recordable, diffable, and mergeable for free:

| Facade call | Emitted operation | Conflict unit |
|---|---|---|
| `rename(id, newName)` | `AttributeOperation(id, "name", old, new)` | `(id,"name")` |
| `move(id, toFolder)` | `SingleReferenceOperation(id, "container", …, from, to)` | `(id,"container")` |
| `reorder(folder, id, i→j)` | `MReferenceMoveOperation(folder, "contents", id, i, j)` | `(folder,"contents")` |
| `createFolder(parent, name)` | `CompositeOperation[create + link container]` | — |
| `createModel(folder, name, root)` | `CompositeOperation[create domain root + create Model + link + point root]` | — |
| `delete(id)` | require-empty `CompositeOperation`, or cascade over requires-closure | — |
| `search(query, …)` | read-only walk from `STRUCTURE_ROOT` | — |

### 6.4 Uniqueness & search

- **Uniqueness is per-folder**, by `name` across all `StructureNode`s (folders and models share
  one sibling namespace). Global uniqueness is deliberately avoided — it is hostile to merges.
  Enforced by a **NEW `SiblingUniquenessConstraint`** (`IntegrityConstraint`, soft) and
  hard-checked in `CommitValidator`.
- **Search** — a read-only walk of the structure elements already in the checked-out `Project`
  (no server round-trip): fuzzy name match + filters (folder scope, metamodel, kind), returning
  `(id, path, kind)` with the full path answering "where does this live".

### 6.5 Collision UX

A collision is a **duplicate `name` among siblings**. Offline turns this from one interaction
into a problem with **three surfaces** and a distinction the online design never needed:
*name-collision* (different ids, same name) vs *element-conflict* (same id, same feature).

#### 6.5.1 Two axes — never conflate them

| | Same element (same `ModelElementId`) | Different elements |
|---|---|---|
| **Same feature edited** (`name`/`container`) | **element-conflict** → operation-level **HARD**; `Merger` + policy (§8) | n/a |
| **Same resulting name** in one folder | rename onto own old name = no-op | **name-collision** → integrity **SOFT** (§8.5); suffix/prompt |

`ConflictDetector` sees only *element-conflicts* — two edits to `(id,"name")`. It **cannot** see
a *name-collision*: two creates/renames on different ids touch different features, so they merge
cleanly and only *then* violate sibling-uniqueness. That violation is caught by the integrity
layer as a **soft** conflict — which is exactly why name-collisions are mergeable and
element-conflicts are not.

#### 6.5.2 Three surfaces where a collision appears

```mermaid
sequenceDiagram
    participant F as Facade (local)
    participant CV as CommitValidator (server)
    participant IC as Integrity (post-merge)
    Note over F: 1 · LOCAL — same checked-out project
    F->>F: pre-check siblings before recording
    F-->>F: no-clobber default → resolved offline
    Note over CV: 2 · COMMIT — head gained a sibling since base
    F->>CV: commit(changePackage)
    CV-->>F: REJECT (sibling-uniqueness / stale base)
    F->>F: update → sibling now local → resolve → re-commit
    Note over IC: 3 · MERGE — concurrent same name, different ids
    F->>IC: update integrates both (no op-conflict)
    IC-->>F: SOFT conflict (duplicate name)
    F->>F: auto-suffix or prompt
```

1. **Local (facade-time).** The facade holds the whole checked-out structure and pre-checks
   siblings *before* recording. Default is **no-clobber**: refuse, return the conflicting id + a
   deterministic suggested name. Fully resolvable with no network.
2. **Commit-time.** Local was clean but head gained a colliding sibling since base. Optimistic
   `commit` is rejected (`CommitValidator` sibling-uniqueness, or plain stale-base). Recovery:
   `update` pulls the sibling → the collision becomes *local* → resolve → re-commit.
3. **Merge/update-time.** Two clients concurrently create/rename to one name on **different ids**
   under one folder. `Merger` integrates both (no operation conflict); the integrity layer then
   raises a **soft** conflict, resolved by auto-suffix or the interactive resolver.

#### 6.5.3 Taxonomy by node kind

| Incoming vs existing | Default | Resolvable by |
|---|---|---|
| Model vs Model (diff id, same name) | refuse / soft conflict | rename · skip · replace |
| Folder vs Folder | refuse / soft conflict | rename · skip · **merge** (union children, recurse) |
| Model vs Folder (type-mismatch) | **hard, structural** | rename · skip only — never replace/merge |
| Move a folder into its own subtree (cycle) | **hard reject** | never — acyclicity invariant |

Type-mismatch and cycles are structural: no `on_conflict` strategy overrides them, at the facade
*or* in `CommitValidator`.

#### 6.5.4 Resolution strategies

`on_conflict = {fail | skip | rename | replace | merge}`, mirroring the `mv` contract, with
structure-specific semantics:

- **rename** — auto-suffix the incoming node's `name` (deterministic, §6.5.5). Touches only
  `(id,"name")`; never needs force.
- **replace** — the incoming node takes the name; the **displaced** node is handled explicitly.
  Because `Model.root` is a **cross-reference by id**, replace can never dangle a domain
  reference — the only question is the displaced `Model`'s domain tree:
  - `replace --keep-orphan` (default): displaced `Model` is auto-renamed, its domain root
    untouched.
  - `replace --cascade`: a `CompositeOperation` deletes the displaced `Model` **and** its domain
    subtree (requires-closure), reversible.
- **merge** — folders only: re-parent each child of the incoming folder into the existing one
  (`SingleReferenceOperation(child,"container",…)` per child), recursing the policy on each
  child; a cycle check runs before any move.
- **skip / fail** — leave both in place / abort with a report.

**Reference safety.** No strategy dangles a domain reference: `name`/`container` are the only
mutated features and `root` is by immutable id. Only `replace --cascade` deletes domain content,
and only on explicit request.

#### 6.5.5 Deterministic offline auto-rename

A counter suffix is wrong offline: two disconnected clients would both mint `Grimm-2`, which
re-collides on merge. Auto-rename therefore suffixes with a **short digest of the node's own
`ModelElementId`** — stable, and distinct across independently-created nodes:

```
autoName(node):
    return node.name + "-" + shortHash(node.id.value())    // e.g. "Grimm-a1b2"
```

Two clients' auto-renames differ (different ids) and never re-collide; re-running resolution is
idempotent (a node already carrying its own-id suffix is left alone).

#### 6.5.6 Interactive resolution

The facade drives the same interactive flow specified for `mv` — per-collision prompt
(`skip / rename / replace / view`), an "apply to all remaining" shortcut, and a `view` sub-view
rendering **structure-aware** diffs (folder → child-set compare; model → name + metamodel +
domain-root identity, with a "same content / copied-from" signal). It is a resolver seam a
frontend can implement:

```
interface DirectoryConflictResolver:                    // NEW
    resolve(Collision) -> Resolution{ SKIP | RENAME(name) | REPLACE(disposition) | MERGE }
```

For **merge-time** soft collisions the resolver is invoked during `update`/`sync`, layered on the
existing `InteractiveMergePolicy` seam — one pass settles element-conflicts (hard) and
name-collisions (soft) together, each logged to `MergeAuditLog`. A headless caller supplies a
fixed policy instead (e.g. always auto-rename incoming) — the directory analog of
`HeadlessMergePolicy`.

#### 6.5.7 Where enforced

| Check | Facade (local) | `SiblingUniquenessConstraint` (soft) | `CommitValidator` (hard) |
|---|---|---|---|
| sibling-unique name | pre-check, no-clobber | warn / soft conflict post-merge | reject at commit |
| tree acyclic (move) | pre-check | — | reject |
| type-mismatch name | pre-check | — | reject |
| `Model.root` resolves to a live domain root | — | warn | reject |

The facade catches the common case early and offline; the constraint surfaces merge-time
duplicates as soft conflicts; `CommitValidator` is the backstop that never lets a malformed
structure reach a version.

### 6.6 Offline identity

New folders/models get a `ModelElementId.create()` (UUID) **at creation, offline**. Ids are
final immediately, so an offline-created model reconciles at sync with no rewrite — the same
property the domain model already relies on (spec §4.1).

---

## 7. Offline Editing & Synchronization

The lifecycle reuses `SynchronizationController` and `SyncResults` unchanged; the workspace
orchestrates it.

### 7.1 Project-space lifecycle

```mermaid
stateDiagram-v2
    [*] --> Absent
    Absent --> Local: share(projectId)  (new project, base=v0)
    Absent --> Local: checkout(projectId)  (fetch head → state.snap)
    Local --> Dirty: edit (ApiChangeRecorder records op → pending.log)
    Dirty --> Dirty: more edits
    Dirty --> Local: commit  (COMMITTED → clear pending, advance base)
    Local --> Local: update  (UP_TO_DATE / UPDATED)
    Dirty --> Conflicted: update finds hard conflict
    Conflicted --> Local: merge via HeadlessMergePolicy (MERGED)
    Conflicted --> Dirty: abort (CONFLICT, workspace untouched)
    Dirty --> Local: sync  (locked update+commit → SYNCED)
    Local --> [*]: close (persist)
```

### 7.2 Commit / update / sync sequence

```mermaid
sequenceDiagram
    actor Dev
    participant WS as Workspace SDK
    participant PS as ProjectSpace
    participant SC as SynchronizationController
    participant EP as RepositoryEndpoint
    participant SRV as Server

    Dev->>WS: edit model (offline)
    WS->>PS: ApiChangeRecorder.setAttribute(...)
    PS->>PS: record op → pending.log (durable)
    Note over Dev,PS: ...network returns...
    Dev->>WS: sync("msg")
    WS->>SC: sync(logMessage)
    SC->>EP: acquireLock(projectId)
    SC->>EP: headOf / getChanges(base, head)
    EP->>SRV: fetch incoming ops
    SC->>SC: conflict gate + Merger (if pending)
    SC->>EP: commit(base, ChangePackage, CommitToken)
    EP->>SRV: optimistic append (exactly-once via token)
    SRV-->>SC: new VersionId
    SC->>EP: releaseLock
    SC-->>WS: SyncResult(SYNCED, newBase)
    WS->>PS: clear pending, advance base, rewrite state.snap
```

### 7.3 Change tracking

Edits flow through a `ChangeRecorder` (default `ApiChangeRecorder`; EMF frontends use
`NotificationChangeRecorder`/`CommandStackChangeRecorder`/`TransactionalChangeRecorder`). Each
edit is an attribute/reference/create-delete operation appended to the durable pending log,
already carrying old/new values for reversibility. Composites group atomic units. Canonization
(`ProjectSpace.canonizePending()`) collapses redundant edits at commit (edit-then-undo stores
nothing).

### 7.4 Offline capability

Per spec §7.4 and unchanged here: operations record locally against the last base version. On
reconnect the workspace runs `update` (integrating others' work, merging if needed) then
`commit`. If the `UserSession` expired while offline, the workspace re-establishes it lazily
(re-login via stored credentials, or prompt) **before** the first server call — local editing
never blocks on session state.

---

## 8. Versioning, History & Conflict/Merge

All reused; the workspace surfaces them.

- **Time-travel.** `VersioningEngine.resolve(projectId, VersionId)` materializes any stored
  version (nearest snapshot + replay). The workspace exposes `checkoutVersion(id, version)`
  into a detached read-only project space for inspection or diff.
- **History & diff.** `HistoryBrowser` gives per-version `VersionInfo` (author/time/message +
  `ChangeSummary`) and operation-level `Diff` between any two versions — surfaced as
  `history` / `diff` facade calls and CLI commands.
- **Conflict/merge.** `FineGrainedConflictDetection` gates `update`; on a hard conflict the
  workspace drives `Merger` under a `HeadlessMergePolicy` (`abort` default, `prefer-local`,
  `prefer-incoming`, or an interactive resolver frontend). Structural edits (rename/move a
  model) conflict on their single feature exactly like any model edit (§6.3), so the folder
  overlay merges with no special machinery.

Structure and domain edits share **one per-project history**, so a cross-model refactor
(create a folder, move models, re-point a reference) commits, merges, and reverts atomically.

---

## 9. Import / Export

Whole-workspace and per-project portability for backup and transfer.

- **Export.** `export(target)` writes a self-contained bundle: the registry (handles + server
  infos), and per project the materialized `state.snap` + `pending.log` + header. **Secrets
  are scrubbed by default** (never exported) — mirroring the "never commit credentials" rule.
  A per-project `exportProject(id, target)` exports one project space.
- **Import.** `import(bundle)` reconstitutes the workspace (or merges a project into an
  existing workspace), validating the store format version and running forward-migration if
  the bundle predates the current format. On id/name collision with an existing workspace,
  the same `on_conflict` policy as §6.5 applies at the project-handle level.
- **Format versioning.** The bundle carries a `formatVersion`; import refuses a newer major
  and migrates an older one. Export is deterministic so bundles are diffable/checksummable.

---

## 10. Near-Real-Time Synchronization (later phase)

Specified as a seam, not built in v1. The primitive already exists: `RealtimeSynchronizer`
is a background poller that runs `update()` on a cadence behind an `UpdateGuard`.

```mermaid
sequenceDiagram
    participant RT as RealtimeSynchronizer
    participant SC as SynchronizationController
    participant EP as RepositoryEndpoint
    loop every cadence (or on VersionEvent)
        RT->>SC: update(policy)
        SC->>EP: headOf / getChanges
        alt incoming changes
            SC->>SC: apply / merge (same engine as §8)
            SC-->>RT: UPDATED / MERGED
        else none
            SC-->>RT: UP_TO_DATE
        end
    end
```

Phased extension: (1) event-driven trigger — subscribe to server `VersionEvent`
(`NotificationTransport`) instead of polling; (2) presence — who is editing which model
(structure-node granularity); (3) live operation streaming with optimistic apply. All reuse
the §8 conflict/merge engine; **explicit `commit` stays the durable, versioned checkpoint** —
live sync is a faster `update`, never a replacement for commit.

---

## 11. Workspace SDK (facade)

A single façade over the registries, locator, and Core SDK. Pseudo-code of the surface:

```
class WorkspaceSdk:                              // NEW — Tier A, headless
    // --- lifecycle ---
    static open(root = ~/.vellum) -> WorkspaceSdk        // locate + recover
    close()                                              // persist all

    // --- servers & sessions ---
    addServer(id, host, port, protocol, repo) -> ServerInfo
    removeServer(id)
    login(serverId, username, password, remember=false) -> UserSession
    logout(serverId)

    // --- projects ---
    share(serverId, localName, fromProject) -> ProjectSpace
    checkout(serverId, projectId, localName) -> ProjectSpace
    list() -> List<ProjectSpaceHandle>
    use(localName) -> ProjectSpace                       // materialize (lazy)
    forget(localName, purge=false)                       // drop handle (+delete state)

    // --- editing & sync (delegate to Core SDK) ---
    edit(localName) -> ApiChangeRecorder                 // records to durable pending log
    commit(localName, message) -> CommitResult
    update(localName, policy=abort) -> UpdateResult
    sync(localName, message) -> SyncResult

    // --- directory (over reserved structure) ---
    dir(localName) -> DirectoryFacade                    // tree / resolve / create / rename / move / delete / search
    // move/rename/delete take on_conflict={fail|skip|rename|replace|merge} + optional DirectoryConflictResolver (§6.5)

    // --- history ---
    history(localName) -> List<VersionInfo>
    diff(localName, fromVersion, toVersion) -> Diff
    checkoutVersion(localName, version) -> ReadOnlyProjectSpace

    // --- portability ---
    export(target) ; exportProject(localName, target)
    static import(bundle, into=~/.vellum)
```

**Invariants the facade guarantees:** every mutating call leaves the managed store durable
before returning; `use()` is idempotent (returns the live space if already open); sync calls
route through the origin server's `ServerInfo` + matching active `UserSession`, re-logging in
if expired.

---

## 12. CLI Surface

Extend the existing `cli/Cli` (which already has `login/share/checkout/use/create/set/commit/
update/sync/branch/history`) with workspace, server, and directory commands. New commands in
**bold**; existing ones gain durability by routing through `WorkspaceSdk`.

| Command | Purpose | Backing |
|---|---|---|
| **`remote add <id> <host> <port> [--hessian] <repo>`** | register a server | `addServer` |
| **`remote list`** | list servers | registry |
| `login <id> <user> <pw> [--remember]` | authenticate | `UserSession.login` |
| `share <localName> <projectId>` | publish a new project | `share` |
| `checkout <id> <projectId> <localName>` | fetch a project | `checkout` |
| **`projects`** | list local project spaces | `list` |
| `use <localName>` | select active project | `use` |
| **`ls [path]` / `tree [path]`** | browse the folder overlay | `dir().tree` |
| **`mkdir <path>`** | create a folder | `dir().createFolder` |
| **`newmodel <path> <metamodel>`** | create a model | `dir().createModel` |
| **`mv <path> <dest> [--on-conflict …]`** | rename/move a model or folder | `dir().move/rename` |
| **`rm <path> [-r]`** | delete (require-empty / cascade) | `dir().delete` |
| **`find <query> [--in <path>] [--kind …]`** | search models | `dir().search` |
| `set <id> <feature> <value>` | edit a domain element | `edit()` |
| `commit <msg>` / `update [--prefer-…]` / `sync <msg>` | synchronize | Core SDK |
| `history` / **`diff <v1> <v2>`** | inspect versions | `HistoryBrowser` |
| **`export <file>` / `import <file>`** | portability | `export`/`import` |

The CLI stays **headless and scriptable** (`execute(line) -> String`), and uses a
`HeadlessMergePolicy` (no interactive prompt) — the interactive resolver is a frontend concern.

---

## 13. Security & Credentials

- **Session model (reused).** Server-issued `SessionId` on every guarded call; the workspace's
  `UserSession` caches it with an `expiresAt` and refreshes/re-logins as needed.
- **Credential store (NEW SPI).** `CredentialStore` with the repo's SPI-everywhere style:

```
interface CredentialStore:                       // NEW
    store(serverId, username, secret)
    load(serverId, username) -> secret?
    delete(serverId, username)
```

  - Default binding: **OS keychain** (macOS Keychain / Windows Credential Manager / libsecret).
  - Fallback binding: **encrypted file** under `secrets/`, sealed with a local key (reuse the
    crypto `PayloadCipher` — AES-GCM) when no keychain is available.
  - Test/embedded binding: in-memory.
- **Never persisted in the clear.** `workspace.json` and export bundles contain **no secrets**;
  only the credential store (keychain or encrypted file) holds them, and only with `--remember`.
- **Authorization is server-side (reused).** The workspace holds no permissions; every call is
  authorized by `SecuredRepositoryService` under the session (a checked-out project the caller
  loses READ on simply fails to update — authenticated ≠ authorized).

---

## 14. Non-Functional Requirements

| Concern | Requirement |
|---|---|
| **Crash safety** | Any acknowledged edit survives a crash; recovery yields base + replayed pending, never partial state. |
| **Offline completeness** | A workspace opens and edits with no network; `state.snap` removes the re-fetch dependency. |
| **Durability latency** | `SYNC_EACH` (fsync per op) vs `GROUP_COMMIT` (batched) selectable per project space (reused `DurabilityMode`). |
| **Transport independence** | All server access via `RepositoryEndpoint`; HTTP/Hessian/in-process interchangeable. |
| **Metamodel independence** | Core path is EMF-free; the EMF binding (`StructuredEmfRepository`, resource-per-model) is opt-in `provided`. |
| **Scalability** | Large models stream-checkout per partition (Tessera fragmentation on `Model.root`), not whole-project. |
| **Determinism** | Export bundles and canonized change packages are deterministic (diffable, checksummable). |
| **Security** | Secrets only in the credential store; TLS for HTTPS transport; sessions expire and refresh. |

---

## 15. Extension Points (SPIs)

Reusing the codebase's strategy-everywhere style. **Bold** = introduced by this spec.

| Concern | SPI | Default | Production binding |
|---|---|---|---|
| **Credential storage** | **`CredentialStore`** | **encrypted-file** | **OS keychain** (Keychain / Cred Mgr / libsecret) |
| **Workspace persistence** | **`WorkspaceStore`** (behind `WorkspaceLocator`) | **filesystem managed store** | custom (e.g. encrypted volume) |
| Change recording | `ChangeRecorder` | `ApiChangeRecorder` | EMF Notification/CommandStack/Transactional |
| Server transport | `RepositoryEndpoint` | `RepositoryHttpClient` (JSON/HTTPS) | `RemoteRepositoryService` (Hessian) |
| Conflict detection | `ConflictDetection` | `FineGrainedConflictDetection` | custom |
| Headless merge | `HeadlessMergePolicy` | `AbortOnHardConflictPolicy` | prefer-local / prefer-incoming / interactive |
| Directory delete policy | `FolderDeletePolicy` (**NEW**, over reserved structure) | require-empty | cascade |
| **Directory collision resolution** (§6.5) | **`DirectoryConflictResolver`** | **fixed policy** (auto-rename incoming) | interactive frontend resolver |
| **Sibling-name integrity** (§6.5) | **`SiblingUniquenessConstraint`** (an `IntegrityConstraint`) | **per-folder, name-based** | custom (e.g. case-insensitive/normalized) |
| Realtime trigger (§10) | `UpdateGuard` / `NotificationTransport` | polling `RealtimeSynchronizer` | server `VersionEvent` push (WebSocket/SSE) |

---

## 16. Implementation Plan

Phased so each step is independently testable and lands on the existing green suite. Every
phase reuses the Core SDK; new code is the workspace layer, persistence, and surface.

```mermaid
graph LR
    P1["P1<br/>ServerInfo +<br/>UserSession +<br/>CredentialStore"] --> P2["P2<br/>Managed store +<br/>WorkspaceLocator +<br/>state.snap recover"]
    P2 --> P3["P3<br/>Workspace aggregate +<br/>lazy ProjectSpace,<br/>route sync via handle"]
    P3 --> P4["P4<br/>DirectoryFacade over<br/>reserved structure<br/>(resolve/create/mv/rm/find)"]
    P4 --> P5["P5<br/>WorkspaceSdk facade +<br/>extended Cli commands"]
    P5 --> P6["P6<br/>Import/Export +<br/>format versioning"]
    P6 --> P7["P7 (later)<br/>Near-real-time:<br/>event trigger, presence"]
```

**P1 — Connections & identity.** `ServerInfo` (+`endpoint()` factory over the existing
clients), client-side `UserSession` (login/refresh/expiry over `RepositoryHttpClient.login`),
`CredentialStore` SPI with in-memory + encrypted-file + keychain bindings. *Tests:* endpoint
selection per protocol; session expiry & lazy re-login; secret never in plaintext registry.

**P2 — Managed store & recovery.** Filesystem store layout; `WorkspaceLocator.locate/persist/
recover`; add `state.snap` materialized persistence and offline `recover` (base = snap + replay
pending, no server). *Tests:* open offline; crash mid-op → torn record dropped, state intact;
atomic snap rename.

**P3 — Workspace aggregate.** `Workspace` + `ProjectSpaceHandle`; lazy `use()`; construct
`SynchronizationController` per handle from origin `ServerInfo` + `UserSession`; persist on
every mutation. *Tests:* two project spaces from two servers in one workspace; commit/update/
sync routed correctly; reopen restores handles.

**P4 — Directory facade & collisions.** `DirectoryFacade` over the reserved structure
(`resolve`/`pathOf`, create/rename/move/delete emitting the structure operations, search); the
`SiblingUniquenessConstraint`; and the three-surface collision UX (§6.5) — facade no-clobber
pre-check, `on_conflict` strategies with deterministic id-hash auto-rename, and the
`DirectoryConflictResolver` seam wired into `update`/`sync` for merge-time soft collisions.
*Tests:* path↔id round-trip; local move no-clobber + each strategy; type-mismatch/cycle hard
reject; offline create gets a final id; two clients' same-name creates auto-rename distinctly
(no re-collision); element-conflict (same id) stays a hard merge while name-collision resolves
soft; commit-time rejection → update → re-commit loop.

**P5 — SDK & CLI.** `WorkspaceSdk` façade; extend `cli/Cli` with `remote/projects/ls/tree/
mkdir/newmodel/mv/rm/find/diff` and route existing verbs through the SDK (gaining durability).
*Tests:* scripted `execute(line)` end-to-end; durable across a simulated restart.

**P6 — Import/Export.** Whole-workspace + per-project bundles, secret-scrubbed, format-versioned
with forward migration. *Tests:* export→import round-trip; secrets absent; older-format import
migrates; collision policy at handle level.

**P7 — Near-real-time (later).** Event-driven trigger over `NotificationTransport`, presence,
optional live operation streaming — all over the §8 engine, commit remaining the durable
checkpoint.

---

*End of specification.*
