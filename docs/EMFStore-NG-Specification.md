# EMFStore-NG — Specification

**An operation-based, offline-capable version control repository for EMF models.**

Status: Draft · Audience: implementers & architects · Deliverable: this document.

---

## Table of Contents

- [1. Purpose & Scope](#1-purpose--scope)
  - [1.1 Features in scope](#11-features-in-scope)
  - [1.2 Non-goals](#12-non-goals)
  - [1.3 Design principles](#13-design-principles)
- [2. Terminology (Glossary)](#2-terminology-glossary)
- [3. Architecture Overview](#3-architecture-overview)
  - [3.1 Component responsibilities](#31-component-responsibilities)
  - [3.2 Client core SDK & frontends](#32-client-core-sdk--frontends)
- [4. Domain Model](#4-domain-model)
  - [4.1 Model & element model](#41-model--element-model)
  - [4.2 Operation taxonomy](#42-operation-taxonomy)
  - [4.3 Version model](#43-version-model)
- [5. Change Tracking (Client)](#5-change-tracking-client)
  - [5.1 Recording via EMF notifications](#51-recording-via-emf-notifications)
  - [5.2 Detecting composites via the command stack](#52-detecting-composites-via-the-command-stack)
  - [5.3 Canonization](#53-canonization)
  - [5.4 Change-recording backends](#54-change-recording-backends)
- [6. Repository & Versioning (Server)](#6-repository--versioning-server)
  - [6.1 Project lifecycle](#61-project-lifecycle)
  - [6.2 Version tree, branches, snapshots](#62-version-tree-branches-snapshots)
  - [6.3 History & differencing API](#63-history--differencing-api)
- [7. Synchronization Protocols](#7-synchronization-protocols)
  - [7.1 Commit (optimistic)](#71-commit-optimistic)
  - [7.2 Update (optimistic, with conflict detection)](#72-update-optimistic-with-conflict-detection)
  - [7.3 Sync (locked update + commit)](#73-sync-locked-update--commit)
  - [7.4 Offline capability](#74-offline-capability)
- [8. Conflict Detection](#8-conflict-detection)
  - [8.1 Formal relations](#81-formal-relations)
  - [8.2 Conservative approximation](#82-conservative-approximation)
  - [8.3 Strategy pattern (pluggable)](#83-strategy-pattern-pluggable)
  - [8.4 Fine-grained strategy (default) — pseudo-code](#84-fine-grained-strategy-default--pseudo-code)
  - [8.5 Severity levels: hard vs soft](#85-severity-levels-hard-vs-soft)
- [9. Interactive Merging](#9-interactive-merging)
  - [9.1 Phase 1 — Decisions](#91-phase-1--decisions)
  - [9.2 Phase 2 — Rerecording](#92-phase-2--rerecording)
  - [9.3 Merge UI & extensibility](#93-merge-ui--extensibility)
- [10. Authentication & Authorization](#10-authentication--authorization)
- [11. Repository Mining / Data Extraction](#11-repository-mining--data-extraction)
- [12. Persistence](#12-persistence)
- [13. Operations & Administration](#13-operations--administration)
  - [13.1 Administration architecture](#131-administration-architecture)
  - [13.2 Administrative features (content, access, history)](#132-administrative-features-content-access-history)
  - [13.3 Operational features (running the server)](#133-operational-features-running-the-server)
  - [13.4 Metamodel evolution & model migration (Cambium)](#134-metamodel-evolution--model-migration-cambium)
  - [13.5 Operation-history migration (full-fidelity)](#135-operation-history-migration-full-fidelity)
  - [13.6 Cross-cutting considerations](#136-cross-cutting-considerations)
- [14. Non-Functional Requirements](#14-non-functional-requirements)
- [15. Extension Points (Summary)](#15-extension-points-summary)
- [16. Implementation Plan](#16-implementation-plan)
  - [Phase 0 — Foundations](#phase-0--foundations)
  - [Phase 1 — Client change tracking (Core SDK)](#phase-1--client-change-tracking-core-sdk)
  - [Phase 2 — Server versioning & persistence](#phase-2--server-versioning--persistence)
  - [Phase 3 — Synchronization (Core SDK)](#phase-3--synchronization-core-sdk)
  - [Phase 4 — Conflict detection (Core SDK)](#phase-4--conflict-detection-core-sdk)
  - [Phase 5 — Merging (Core SDK + RCP frontend)](#phase-5--merging-core-sdk--rcp-frontend)
  - [Phase 6 — Security](#phase-6--security)
  - [Phase 7 — History UI, soft-conflict server, mining](#phase-7--history-ui-soft-conflict-server-mining)
  - [Phase 8 — Operations & administration (§13)](#phase-8--operations--administration-13)
  - [Phase 9 — Client frontends beyond RCP (§3.2)](#phase-9--client-frontends-beyond-rcp-32)
  - [Phase 10 — Extension & hardening](#phase-10--extension--hardening)
- [Appendix A — Conflict/Requires Cheat Sheet](#appendix-a--conflictrequires-cheat-sheet)
- [Appendix B — Worked Migration Example (Phase 8 fixture)](#appendix-b--worked-migration-example-phase-8-fixture)

---

## 1. Purpose & Scope

EMFStore-NG is a repository to **store, distribute, and collaborate** on EMF-based
entities (models/data). It is an **operation-based Version Control System (VCS)** for
models built on the Eclipse Modeling Framework. Unlike file-based VCS (Git, SVN)
that manage the *textual serialization* of models, EMFStore-NG understands the
model **graph structure** and therefore performs change tracking, conflict
detection, and merging on the **model level**. Invalid serializations or dangling
links after a merge cannot occur.

This is a **modernized re-design** ("NG") of the classic EMFStore, retaining the
proven operation-based core but with a cleaner, fully pluggable architecture. It
targets the **classic technology surface**: EMF/Ecore models, Java server and
client, Eclipse RCP for the merge and history UIs.

### 1.1 Features in scope

| Area | Feature |
|------|---------|
| Collaboration | Synchronization of clients with the server (commit / update / sync) |
| Collaboration | Offline capability (optimistic concurrency) |
| Collaboration | Conflict detection of concurrent changes (fine-grained, model level) |
| Collaboration | Interactive merging (operation-based, two-phase) |
| Security | Authentication (pluggable; **LDAP** default) & Authorization (pluggable; **ACL** default) |
| Versioning | Fine-grained history (attribute-level change log) |
| Versioning | Branching |
| Versioning | Differencing / comparison of versions |
| Versioning | History browser |
| Analytics | Repository mining / data extraction |
| Evolution | Model upgrade across metamodel versions (via **Cambium**; §13.4) |
| — | Every strategy (conflict detection, merge, auth) is **extensible & customizable** |

### 1.2 Non-goals

- Not a general file/document VCS; it versions EMF models, not arbitrary files.
- Real-time co-editing (operational transformation on keystrokes) is out of scope;
  synchronization is commit/update-based.
- Eclipse RCP is the **reference editing frontend**; the headless Client Core SDK,
  CLI, and read/admin web console are in scope (§3.2), but **browser-based editing**
  (Tier B, server-hosted edit sessions) is a v1 non-goal — it forgoes offline
  capability and is deferred to a later extension.

### 1.3 Design principles

1. **Operation-based**: changes are *recorded as operations* as they happen — no
   post-mortem differencing needed for change tracking.
2. **Model-level, not text-level**: eliminates the impedance mismatch between flat
   textual VCS and graph-based models; one structural change = one operation, not
   many line changes.
3. **Optimistic by default**: supports offline work and scales in the number of
   clients; conflicts are detected and resolved when they occur.
4. **Conservative correctness**: the conflict detector may over-report (false
   positives allowed) but must **never miss a real conflict** (no false negatives).
5. **Pluggable everything**: conflict detection, merge behavior, authentication,
   authorization, and persistence are strategies replaceable at runtime.

---

## 2. Terminology (Glossary)

| Term | Definition |
|------|------------|
| **Entity / Model** | An EMF (Ecore) model instance — a directed attributed graph. |
| **ModelElement** | A node of the model graph, uniquely identified by a `ModelElementId`, holding attribute values and references to other nodes. |
| **ModelElementId** | Stable unique identifier of a model element (`id: String`). |
| **Feature** | A structural property of an element: an **attribute** (simple value) or a **reference** (link to element(s)). |
| **Project** | The unit of sharing/versioning; a container of model elements. |
| **Operation** | A recorded, reversible transformation of the model (see §4). |
| **ChangePackage** | The ordered list of operations that transform one version into the next, plus admin info (user, timestamp, log message). |
| **Version** | An immutable stored state of a project, identified by a version identifier; a node in the version tree. |
| **Branch** | A named line of versions diverging from a common ancestor. |
| **Snapshot** | A full serialized project state attached to some versions for fast checkout. Its serialized content type embeds the metamodel version (§13.4). |
| **EModelEvolution** | Cambium's declarative record of a model family's version lineage and one-step migrators; the server's versioned-metamodel registry (§13.4). |
| **Migrator** | Cambium's one-step, delta-only transform from one metamodel version to its successor (a `VersionCopier`). |
| **OperationMigrator** | Full-fidelity migration component that rewrites stored operations in change packages for one lineage step, reusing the `Migrator`'s delta maps so pre-migration history stays replayable (§13.5). |
| **Workspace** | The client-side container of local project copies. |
| **ProjectSpace** | Client-side handle for one shared/checked-out project: local state + pending (uncommitted) operations + base version. |
| **Base version** | The server version a local ProjectSpace was last synchronized to. |
| **Session** | An authenticated connection between a client and the server. |

---

## 3. Architecture Overview

EMFStore-NG has two deployable components: a **standalone server** (the model
repository) and a **client** (embedded into a modeling application).

```mermaid
graph TB
    subgraph Client["Client (embedded in modeling app)"]
        APP[Modeling Application / Editors]
        CT[Change Tracker<br/>EMF notifications + command stack]
        WS[Workspace / ProjectSpace<br/>local state + pending ops + base version]
        SYNC[Sync Controller<br/>commit / update / sync]
        MRG[Merger + Merge UI]
        HB[History Browser UI]
        API_C[Server Access Layer<br/>client stub]
    end

    subgraph Server["Server (standalone repository)"]
        API_S[Service Interface<br/>projects, versions, sync, history]
        AUTH[Auth Subsystem<br/>AuthN + AuthZ strategies]
        VCS[Versioning Engine<br/>version tree, change packages, snapshots]
        CDM[Conflict/Merge Support<br/>strategies, soft-conflict computation]
        PERS[Persistence<br/>change-package log + snapshots]
        MINE[Repository Mining / Extraction]
    end

    APP --> CT --> WS
    WS <--> SYNC
    SYNC <--> MRG
    SYNC --> API_C
    HB --> API_C
    API_C <-->|Service protocol| API_S
    API_S --> AUTH
    API_S --> VCS
    API_S --> CDM
    VCS --> PERS
    CDM --> VCS
    MINE --> PERS
```

### 3.1 Component responsibilities

**Server**
- **Service Interface** — remote API for sharing/checkout, commit/update/sync,
  history and diff queries. Every call carries a `SessionId` and is guarded by Auth.
- **Auth Subsystem** — authenticates users and authorizes each operation against
  project permissions; both are pluggable strategies.
- **Versioning Engine** — owns the version tree; appends change packages, creates
  branches, materializes any version from snapshots + change packages.
- **Conflict/Merge Support** — hosts the conflict-detection strategy; computes
  server-side soft conflicts (e.g. model-integrity checks) asynchronously.
- **Persistence** — durably stores versions, change packages, and snapshots
  (primary design in §12; DB backend as extension point).
- **Repository Mining** — batch data extraction over the stored history for
  analytics (e.g. reconstructing update events, conflict statistics).

**Client** — the boxed items split into a reusable **Client Core SDK** (headless,
Eclipse-free) and **frontends** built on it (§3.2):
- **Change Tracker** *(core)* — records operations from EMF notifications and groups
  them into composites via the command-stack listener (§5).
- **Workspace / ProjectSpace** *(core)* — holds local project copies, the list of
  pending operations, and the base version per project.
- **Sync Controller** *(core)* — executes commit/update/sync protocols (§7).
- **Merger** *(core)* — drives the two-phase operation-based merge (§9); the
  interactive decision UI is a **frontend** concern, and non-interactive frontends
  supply a `HeadlessMergePolicy` (§3.2) instead.
- **Server Access Layer** *(core)* — the service-protocol client stub.
- **Merge UI / History Browser** *(frontend)* — the RCP presentation of merge
  decisions and of the version tree, branches, change logs, and diffs.

### 3.2 Client core SDK & frontends

The RCP UI is one **frontend**; the reusable asset is the **Client Core SDK**. The
SDK's defining responsibilities — change tracking, ProjectSpace, sync, and
merge/rerecording — require an **EMF runtime on the client**. That constraint sorts
client options into three tiers.

```mermaid
graph TB
    subgraph CoreSDK["Client Core SDK — headless, Eclipse-free, EMF runtime"]
      CT[Change Tracker] ; WS[Workspace / ProjectSpace]
      SC[Sync Controller] ; MG[Merger + HeadlessMergePolicy]
      SA[Server Access Layer]
    end
    subgraph TierA["Tier A — full editing clients (JVM + EMF)"]
      RCP[Eclipse RCP UI<br/>reference frontend]
      CLI[CLI client]
      IDE[Other JVM IDE integrations]
      BOT[Automation / CI / bots]
    end
    subgraph TierB["Tier B — thin / remote-model clients"]
      WEBED[Web editor<br/>server-hosted EMF session]
    end
    subgraph TierC["Tier C — read / query / admin clients"]
      WEBCON[Web console: history, diff, admin]
      REST[REST clients — any language]
      VIEW[Mobile / read-only viewers]
    end
    TierA --> CoreSDK
    TierB -. gateway .-> GW[REST/JSON Gateway] --> CoreSDK
    TierC -. query / admin API .-> GW
```

| Client | Tier / capability | Offline | Notes |
|--------|-------------------|---------|-------|
| **Headless client SDK** (pure-Java library) | A — full edit, programmatic | Yes | The foundation the RCP UI and all other clients sit on; must be **Eclipse-free** so it embeds in any JVM app or server job. |
| **CLI client** | A — full edit, scriptable | Yes | share/checkout/commit/update/sync/history/branch for automation & CI; uses a `HeadlessMergePolicy` (no interactive merge). |
| **Other JVM IDE integrations** | A — full edit | Yes | Reuse the SDK; only the UI layer differs. |
| **Automation / CI / bots** | A — full edit, non-interactive | Yes | Generate-and-commit, CI conflict/validation checks, migration runners. |
| **Web editing client** | B — full edit, model server-side | No | Editing/change-tracking in a **server-hosted EMF session**; browser is a view (GLSP/EMF.cloud style). Needs the gateway; **no offline**. |
| **Web console** | C — read + admin | No | Read-only over the query API (§6.3) + `AdminService` (§13.1). |
| **REST clients / language bindings** | C — read / query / mining / admin | No | Non-JVM clients can't track model changes locally → scoped to history, diff, mining (§11), administration; **not editing**. |
| **Mobile / read-only viewers** | C — review | No | Browse history, review diffs, approve. |

Cross-cutting:
- **Core-vs-frontend split** is the key structural choice: RCP, CLI, IDEs, and bots
  are thin frontends over one SDK.
- **`HeadlessMergePolicy`** (extension point, §15) lets non-interactive clients
  resolve conflicts without a UI — e.g. *abort on hard conflict*,
  *prefer-local/prefer-incoming*, or a supplied resolver — reusing the §8/§9 engine.
- **REST/JSON gateway** over the §3 service interface enables Tiers B/C (non-JVM,
  browser); it is the transport extension point noted in §15.
- **EMF runtime = offline boundary**: only Tier A gets true offline capability
  (§7.4); Tiers B/C are connectivity-dependent by construction.

---

## 4. Domain Model

### 4.1 Model & element model

A model is a **directed attributed graph** with exactly one spanning tree defined
by *containment* edges; the containment-tree constraint must hold at all times
(no dangling/orphaned elements, no containment cycles).

- `∈` (element operator): is element `e` in model `m`?
- `sub(e)`: elements directly contained in `e`.
- `sub*(e)`: all elements in `e`'s containment subtree.

### 4.2 Operation taxonomy

Every change is an `Operation` referring to exactly **one** `ModelElement` (by
`ModelElementId`). Operations are the atomic units of history, conflict detection,
and merging. Two contracts every operation implements:

- `apply(project)` — transform the project.
- `reverse(): Operation` — produce the inverse operation. Reverse is deterministic
  (`(o⁻¹)⁻¹ = o`) and cancels (`(m + o) + o⁻¹ = m`).
- `canonize()` — normalize the operation (see §5.3).

```mermaid
classDiagram
    class AbstractOperation {
        +apply(project) void
        +reverse() AbstractOperation
        +canonize() void
    }
    class CompositeOperation {
        +subOperations : List~AbstractOperation~
    }
    class CreateDeleteOperation {
        +isDelete : boolean
        +element : ModelElement
    }
    class FeatureOperation {
        +featureName : String
    }
    class AttributeOperation {
        +oldValue : simpleType
        +newValue : simpleType
    }
    class ReferenceOperation {
        +bidirectional : boolean
        +oppositeFeature : String
    }
    class SingleReferenceOperation {
        +oldValue : ModelElementId
        +newValue : ModelElementId
    }
    class MultiReferenceOperation {
        +isAdd : boolean
        +index : int
        +values : List~ModelElementId~
    }
    class MReferenceMoveOperation {
        +oldIndex : int
        +newIndex : int
        +values : List~ModelElementId~
    }
    class ModelElement {
        +id : ModelElementId
    }
    class ModelElementId {
        +id : String
    }

    AbstractOperation <|-- CompositeOperation
    AbstractOperation <|-- CreateDeleteOperation
    AbstractOperation <|-- FeatureOperation
    FeatureOperation <|-- AttributeOperation
    FeatureOperation <|-- ReferenceOperation
    ReferenceOperation <|-- SingleReferenceOperation
    ReferenceOperation <|-- MultiReferenceOperation
    MultiReferenceOperation <|-- MReferenceMoveOperation
    ModelElement "1" --> "*" ModelElementId : refers to
```

Operation classes and semantics:

| Operation | Meaning |
|-----------|---------|
| **CreateDeleteOperation** (`isDelete=false`) | Creates an element together with its containment subtree; the created element is embedded in the operation. |
| **CreateDeleteOperation** (`isDelete=true`) | Deletes an element together with its contents; the deleted element is embedded (so it is reversible). |
| **AttributeOperation** | Sets an attribute feature from `oldValue` to `newValue`. |
| **SingleReferenceOperation** | Sets a single-valued reference from `oldValue` to `newValue`. |
| **MultiReferenceOperation** | Adds (`isAdd=true`) or removes (`isAdd=false`) one or more referenced elements (`values`) at `index` in a multi-valued reference. |
| **MReferenceMoveOperation** | Moves a referenced element from `oldIndex` to `newIndex` in an ordered multi-valued reference. |
| **CompositeOperation** | Groups related sub-operations into one semantic unit (e.g. a refactoring). Atomic for conflict/merge purposes. |

`subOps(co)` yields directly contained operations; `subOps*(co)` yields all,
including nested composites.

### 4.3 Version model

The repository history is a **tree of versions with revision links**. Each version
holds a `ChangePackage` (the operations that produced it from its predecessor) and
**may** hold a full-state `Snapshot`. Any version is materialized by taking the
nearest ancestor snapshot and applying the intervening change packages.

```mermaid
classDiagram
    class Repository {
        +projects : List~ProjectHistory~
    }
    class ProjectHistory {
        +branches : List~Branch~
        +rootVersion : Version
    }
    class Branch {
        +name : String
        +head : Version
    }
    class Version {
        +identifier : VersionId
        +branch : String
        +previous : Version
        +next : List~Version~
        +mergedFrom : Version
    }
    class ChangePackage {
        +operations : List~AbstractOperation~
        +logMessage : LogMessage
    }
    class LogMessage {
        +author : String
        +timestamp : DateTime
        +message : String
    }
    class Snapshot {
        +projectState : SerializedProject
    }

    Repository "1" --> "*" ProjectHistory
    ProjectHistory "1" --> "*" Branch
    ProjectHistory "1" --> "*" Version
    Version "1" --> "1" ChangePackage
    Version "1" --> "0..1" Snapshot
    ChangePackage "1" --> "1" LogMessage
    Version --> Version : previous / next / mergedFrom
```

A `ChangePackage` also records **accounting information** (author, timestamp, log
message) — this is the fine-grained, attribute-level change log surfaced by the
history browser and used by repository mining.

---

## 5. Change Tracking (Client)

### 5.1 Recording via EMF notifications

The Change Tracker registers as an EMF **adapter/notification** listener on the
project's contents. Each EMF `Notification` (set attribute, add/remove reference,
create/delete containment) is translated into the corresponding primitive
operation and appended to the ProjectSpace's pending-operation list.

### 5.2 Detecting composites via the command stack

To capture *semantic* groupings (refactorings, higher-level editor commands), the
tracker registers as a **command-stack listener**, following the command pattern.
All primitive operations recorded during the execution of one editor command are
wrapped into a single `CompositeOperation`. This decouples EMFStore-NG from the
modeling tool — no editor-specific code is required.

This command-stack approach is the composite boundary for the **default**
`NotificationChangeRecorder`; the opt-in `TransactionalChangeRecorder` uses the
transaction boundary instead (see §5.4).

```mermaid
sequenceDiagram
    participant Editor
    participant CmdStack as Command Stack
    participant Tracker as Change Tracker
    participant PS as ProjectSpace (pending ops)

    Editor->>CmdStack: execute(command)
    CmdStack-->>Tracker: commandStackChanged (start)
    activate Tracker
    CmdStack->>Editor: run command body
    Editor-->>Tracker: EMF Notification (set attr)
    Tracker->>Tracker: record AttributeOperation
    Editor-->>Tracker: EMF Notification (add ref)
    Tracker->>Tracker: record MultiReferenceOperation
    CmdStack-->>Tracker: commandStackChanged (end)
    Tracker->>PS: append CompositeOperation(recorded ops)
    deactivate Tracker
```

### 5.3 Canonization

Before storage/comparison, operation lists are **canonized**: redundant or
inverse-adjacent operations are simplified (e.g. set A→B then B→C becomes A→C;
create-then-delete of the same element collapses). Canonization reduces history
noise and the number of spurious conflicts.

### 5.4 Change-recording backends

The mechanism that turns model edits into operations is a **pluggable backend**
(consistent with §1.3), not a fixed choice. Two are specified.

```
interface ChangeRecorder {
    install(editingDomain, projectSpace)   // begin recording into projectSpace.pendingOps
    uninstall()
}
```

Both backends emit `CompositeOperation`s into the ProjectSpace pending list; they
differ in *how* changes are observed and *where* the composite boundary lies.

**`NotificationChangeRecorder` (default).** Adapter-based, per-notification
recording (§5.1) with the command-stack listener for composites (§5.2). Minimal
host requirements — works with any EMF `EditingDomain`, or none. Preserves the
decoupling goal: no assumption about the host's editing infrastructure.

**`TransactionalChangeRecorder` (opt-in).** Uses **EMF Transaction**
(`org.eclipse.emf.transaction`): the host's `ResourceSet` is managed by a
`TransactionalEditingDomain`, and the recorder registers a `ResourceSetListener`.
Changes are recorded from **batched notifications delivered at transaction
boundaries** rather than one-by-one.

```mermaid
sequenceDiagram
    participant Editor
    participant TED as TransactionalEditingDomain
    participant Rec as TransactionalChangeRecorder
    participant PS as ProjectSpace (pending ops)

    Editor->>TED: begin write transaction
    Editor->>TED: mutate model (n changes)
    TED-->>Rec: transactionAboutToCommit(event)
    Rec->>Rec: run local integrity checks (§8.5)<br/>optional trigger command
    alt commit
        TED-->>Rec: resourceSetChanged(event.getNotifications())
        Rec->>Rec: canonize batch (§5.3)
        Rec->>PS: append CompositeOperation(batch)
    else rollback
        Note over Rec,PS: no notifications delivered → nothing recorded
    end
```

Properties this backend adds:

| Property | Benefit |
|----------|---------|
| **Transaction = composite** | Replaces the command-stack listener with a more precise boundary; nested transactions map to nested composites. |
| **Batched notifications** | One delivery per transaction; the whole batch is canonized (§5.3) at once — cheaper on large edits/imports. |
| **Rollback safety** | Aborted edits deliver no notifications, so nothing is recorded — no record-then-reverse cleanup. |
| **Consistent post-state** | The batch includes cascaded/inverse-reference updates; the containment-tree invariant (§4.1) holds at the boundary. |
| **Isolation** | Write-transaction locking gives a defined boundary for **rerecording** (§9.2) and `update` apply (§7.2), which must run inside a write transaction. |
| **Pre-commit integrity** | `transactionAboutToCommit` can evaluate model-integrity (soft) conflicts (§8.5) locally at edit time, not only server-side. |

**Host precondition & trade-off.** This backend requires the host to use a
`TransactionalEditingDomain` and to perform model writes **only inside
transactions** (unprotected writes throw). That increases coupling to a specific
EMF stack, which is why it is **opt-in** and the notification recorder remains the
default. A `NotificationFilter` scopes recording to model resources and
non-transient features.

---

## 6. Repository & Versioning (Server)

### 6.1 Project lifecycle

```mermaid
stateDiagram-v2
    [*] --> LocalOnly : new project (client)
    LocalOnly --> Shared : share() → creates ProjectHistory v0 on server
    Shared --> CheckedOut : checkout() by another client
    Shared --> Shared : commit / update / sync
    CheckedOut --> CheckedOut : commit / update / sync
    Shared --> [*] : delete (authorized)
```

- **Share** — a client pushes a local project to the server, creating a new
  `ProjectHistory` with an initial version (v0, with a snapshot).
- **Checkout** — a client pulls a project at a chosen version into a new
  ProjectSpace (base version = checked-out version).

### 6.2 Version tree, branches, snapshots

- Every commit creates a **new version** whose `previous` link points at the
  commit's base version; the branch head advances.
- A **branch** is created by committing against a non-head base version with a new
  branch name; `mergedFrom` links record cross-branch merges.
- **Snapshot policy**: v0 always has a snapshot; thereafter a snapshot is written
  every *N* versions (configurable) and on branch creation. Materializing a version
  walks back to the nearest snapshot and replays change packages forward. This
  bounds checkout cost while keeping storage compact.

### 6.3 History & differencing API

The server exposes read queries (all authorized):

| Query | Result |
|-------|--------|
| `getHistory(project, range/branch)` | Ordered versions + log messages (change log). |
| `resolveVersion(project, versionSpec)` | Materialized project state at a version. |
| `getChanges(project, from, to)` | Change package(s) between two versions = the diff. |
| `getBranches(project)` | Branch structure of the project history. |

Differencing is **free**: because changes are recorded as operations, the diff
between two versions is simply the concatenation (and canonization) of the change
packages on the path between them — no state comparison required. The history
browser renders this tree, its branches, and per-version change logs.

---

## 7. Synchronization Protocols

Three operations synchronize a ProjectSpace with the server. `commit` and `update`
use **optimistic concurrency**; `sync` uses **pessimistic locking**.

### 7.1 Commit (optimistic)

Push local pending operations to the server as a new version.

```mermaid
sequenceDiagram
    participant C as Client (ProjectSpace)
    participant S as Server (Versioning)

    C->>S: commit(project, baseVersion, changePackage, logMessage)
    alt baseVersion == branch head
        S->>S: append version, advance head
        S-->>C: newVersion
        C->>C: base := newVersion, clear pending ops
    else base is stale (others committed)
        S-->>C: REJECT (head moved)
        Note over C: client must update() first
    end
```

Commit succeeds only if the ProjectSpace's base version is still the branch head.
If other clients committed in the meantime, the commit is **rejected** and the
client must `update` (and possibly merge) first. No locking is held.

### 7.2 Update (optimistic, with conflict detection)

Pull remote change packages committed since the base version and integrate them.

```mermaid
flowchart TD
    A[update: fetch change packages base..head from server] --> B{local pending ops?}
    B -- no --> C[apply incoming ops to local state]
    C --> D[base := head] --> Z[done]
    B -- yes --> E[run Conflict Detector<br/>incoming ops vs local pending ops]
    E --> F{hard conflicts?}
    F -- no --> G[apply incoming ops<br/>local pending ops kept] --> D
    F -- yes --> H[invoke Merger — §9] --> I[rerecord merged ops on local workspace]
    I --> D
```

If the local workspace has no pending changes, incoming operations are simply
applied (conditional associativity guarantees a consistent result regardless of
serialization for non-conflicting ops). If there are pending changes, conflict
detection runs between the **incoming** and **local pending** operation lists; hard
conflicts trigger interactive merging.

### 7.3 Sync (locked update + commit)

`sync` combines update and commit atomically, holding a **project lock** for the
duration so no other client can interleave a commit. It is offered for workflows
that require a guaranteed round-trip without a rejection/retry loop.

```mermaid
sequenceDiagram
    participant C as Client
    participant S as Server

    C->>S: acquireLock(project)
    S-->>C: lock granted
    C->>S: update() (fetch base..head)
    C->>C: detect conflicts + merge locally if needed
    C->>S: commit(mergeResult)
    S-->>C: newVersion
    C->>S: releaseLock(project)
```

The lock is scoped to the project and released on completion or timeout. Because
`commit`/`update` remain lock-free, `sync` is an opt-in, not the default path.

### 7.4 Offline capability

A ProjectSpace works fully offline: operations are recorded locally into the
pending list against the last known base version. On reconnect the client runs
`update` (integrating others' work, merging if needed) then `commit`. This mirrors
distributed VCS workflows but operates on the model, not on files.

---

## 8. Conflict Detection

Conflict detection determines whether two sets of changes interfere. Two operations
**conflict** if the result of applying both depends on their serialization order,
or if applying one renders the other meaningless. Detection is performed on the
**attribute and reference level** of model elements.

### 8.1 Formal relations

Two relations underpin detection and merging (from the operation algebra):

**`conflicts` (`!`)** — symmetric:

| Property | Statement |
|----------|-----------|
| Symmetry | `o ! p ⇒ p ! o` |
| Non-commutability | `∃m: (m+o)+p ≠ (m+p)+o ⇒ o ! p` |
| Non-applicability | `∃m: m+p ≠ m ∧ (m+o)+p = m+o ⇒ o ! p` |
| Composition | `o ! p ∧ o ∈ subOps*(co) ⇒ co ! p` |
| Conditional associativity | `¬(o ! p) ⇒ (m+o)+p = (m+p)+o` |

**`requires` (`≻`)** — asymmetric, transitive: `p ≻ o` means `o` needs `p`.

| Property | Statement |
|----------|-----------|
| Asymmetry | `o ≻ p ⇒ ¬(p ≻ o)` (hence `¬(o ≻ o)`) |
| Transitivity | `o ≻ p ∧ p ≻ q ⇒ o ≻ q` |
| Non-applicability | `∃m: (m+o)+p ≠ m+o ∧ m+p = m ⇒ o ≻ p` |
| Create requirement | `c(e) ≻ o(e)` — any op on `e` requires `e`'s creation |
| Composition | `o ≻ p ∧ p ∈ subOps*(co) ⇒ o ≻ co` |

Merging needs `requires` because operations cannot simply be discarded: an op that
requires another must not be accepted without it.

### 8.2 Conservative approximation

Computing the exact relations for every operation pair is too expensive. The
implemented operators `!!` (conflicts) and `≻≻` (requires) are **conservative
approximations**:

```
o !  p  ⇒  o !! p        (no false negatives; false positives tolerated)
o ≻  p  ⇒  o ≻≻ p
```

The detector may raise a conflict where none strictly exists, but must never miss a
real one.

### 8.3 Strategy pattern (pluggable)

Conflict detection is a **strategy** selected at runtime, so users can supply
custom behavior.

```mermaid
classDiagram
    class ConflictDetector {
        +conflicts(a, b) int
        +requires(a, b) int
    }
    class ConflictDetectionStrategy {
        <<interface>>
        +conflicts(a, b) int
        +requires(a, b) int
    }
    class AlwaysTrueCDStrategy
    class FineGrainedCDStrategy
    class CustomCDStrategy

    ConflictDetector o--> ConflictDetectionStrategy : configured with
    ConflictDetectionStrategy <|.. AlwaysTrueCDStrategy
    ConflictDetectionStrategy <|.. FineGrainedCDStrategy
    ConflictDetectionStrategy <|.. CustomCDStrategy
```

- **AlwaysTrueCDStrategy** — the safest baseline: everything conflicts. Correct but
  maximally coarse.
- **FineGrainedCDStrategy** — the shipped default (§8.4); operates on attribute and
  reference level.
- Methods return an **int severity level** (§8.5), not a boolean.

### 8.4 Fine-grained strategy (default) — pseudo-code

```
function conflicts(a, b):
    if a is Composite:  return max over sub in subOps*(a) of conflicts(sub, b)
    if b is Composite:  return max over sub in subOps*(b) of conflicts(a, sub)

    # delete vs any op touching the same element
    if a is CreateDelete and a.isDelete and b refersTo(a.element):  return HARD
    if b is CreateDelete and b.isDelete and a refersTo(b.element):  return HARD

    if not sameElement(a, b) or not sameFeature(a, b):  return NONE

    # single-valued feature: different target ⇒ hard conflict
    if a,b are (SingleReference | Attribute):
        return HARD if a.newValue != b.newValue else NONE

    # multi-valued reference: consult severity tables (§8.5)
    if a,b are (MultiReference | MReferenceMove):
        return referenceConflictSeverity(a, b)     # HARD | SOFT | NONE

    return NONE

function requires(a, b):
    # any op on an element requires that element's creation
    if b is CreateDelete and not b.isDelete and a refersTo(b.element):  return true
    # add(x) later removed by remove(x) with overlapping values
    if a is MultiReference and not a.isAdd and b is MultiReference and b.isAdd
       and intersect(a.values, b.values) not empty:  return true
    if a is Composite:  return any sub in subOps*(a): requires(sub, b)
    if b is Composite:  return any sub in subOps*(b): requires(a, b_sub)
    return false
```

`refersTo(element)` is true if the op changes one of the element's attributes/
references, or names the element's id as a value in a reference operation.

### 8.5 Severity levels: hard vs soft

Every raised conflict has a severity; only **hard** conflicts require user
interaction, **soft** conflicts are auto-merged with a warning. This minimizes
user decisions.

- **Hard conflict** — both changes cannot coexist without losing one's intent
  (e.g. *delete element* vs *change its attribute*; *add x* vs *remove x*).
- **Soft conflict** — both changes can be incorporated; only a secondary property
  (e.g. reference ordering) is serialization-dependent, or a meta-model integrity
  constraint may be violated.

The relations partition accordingly: `≻ = ≻⁺ ⊎ ≻⁻` and `! = !⁺ ⊎ !⁻` (hard/soft),
with the same conservative-approximation guarantee per partition.

Two soft-conflict families are supported:

1. **Reference-index conflicts** — multi-valued reference changes that differ only
   in resulting order. Severity per the paper's tables:

   *Same referenced element `x` on both sides:*

   |            | add x | remove x | move x |
   |------------|:-----:|:--------:|:------:|
   | **add x**    | soft | **hard** | soft |
   | **remove x** | **hard** | — | — |
   | **move x**   | soft | — | soft |

   *Different referenced elements `x` (one side) and `y` (other side):*

   |            | add x | remove x | move x |
   |------------|:-----:|:--------:|:------:|
   | **add y**    | soft | soft | soft |
   | **remove y** | soft | — | soft |
   | **move y**   | soft | soft | soft |

   (— = no conflict; result is order-independent.)

2. **Model-integrity conflicts** — violations of meta-model constraints (e.g.
   acyclic hierarchies) detected via the **EMF Validation framework**. These are
   global and expensive, need no direct user interaction, and are therefore
   computed **server-side, asynchronously** at configurable intervals (build-server
   style) and surfaced as warnings.

---

## 9. Interactive Merging

When hard conflicts exist, changes are reconciled by **operation-based merging**,
which differs fundamentally from textual merging (RCS/CVS/SVN). It has two phases.

### 9.1 Phase 1 — Decisions

The merger builds a set of **decisions** from the conflict-detection result. Each
decision is a pair of operation sets:

- **local set** — the developer's own not-yet-committed operations,
- **incoming set** — operations already committed by others,

constructed (via the `conflicts`/`requires` transitive closures) so that **at least
one operation in one set can only be accepted if the operations of the other set
are rejected**. The user resolves each decision by choosing which side to keep.

```mermaid
flowchart TD
    A[Conflict Detector: conflicts + requires closures] --> B[Group into Decisions<br/>local set ⟷ incoming set]
    B --> C{for each decision}
    C --> D[User picks: accept local / accept incoming]
    D --> E[Collect accepted ops<br/>+ their required ops]
    E --> F[Merged operation list]
    F --> G[Phase 2: Rerecording]
```

### 9.2 Phase 2 — Rerecording

The merged operation list is **re-applied on the local workspace**. This yields two
properties:

1. The local model now reflects the full merge result.
2. Operations are **executed again in the new context** — semantic operations may
   behave differently than when first recorded. For example, a recorded refactoring
   may now apply to *more* model elements than it originally did. Rerecording
   captures that context-dependent effect, which naive replay of the raw operations
   would miss.

### 9.3 Merge UI & extensibility

The Eclipse RCP client ships a **merge UI** that presents decisions and lets the
user choose per decision, then triggers rerecording. Merge behavior is driven by
the pluggable conflict-detection strategy, so custom strategies change what
decisions are produced without changing the UI.

```mermaid
sequenceDiagram
    participant U as User
    participant M as Merger
    participant CD as ConflictDetectionStrategy
    participant WS as Local Workspace

    M->>CD: detect conflicts (incoming vs local)
    CD-->>M: conflicts + requires closures
    M->>M: build decisions
    loop each hard decision
        M->>U: present decision (local vs incoming)
        U-->>M: choose side
    end
    M->>M: assemble merged op list (+ required ops)
    M->>WS: rerecord (re-apply) merged ops
    WS-->>M: merged local state
```

---

## 10. Authentication & Authorization

Both are **pluggable strategies**; the shipped defaults are **LDAP** (authn) and
**ACL** (authz), consistent with the extensibility theme.

```mermaid
classDiagram
    class AuthenticationStrategy {
        <<interface>>
        +login(credentials) Session
        +logout(session) void
    }
    class LDAPAuthentication
    class CustomAuthentication
    class AuthorizationStrategy {
        <<interface>>
        +checkAccess(session, project, action) void
    }
    class ACLAuthorization
    class CustomAuthorization

    AuthenticationStrategy <|.. LDAPAuthentication
    AuthenticationStrategy <|.. CustomAuthentication
    AuthorizationStrategy <|.. ACLAuthorization
    AuthorizationStrategy <|.. CustomAuthorization
```

- **Authentication** — `login` verifies credentials and returns a `Session`
  (carried as `SessionId` on every subsequent call). LDAP is the default backend.
- **Authorization** — every service call resolves to a `(session, project, action)`
  triple checked by the strategy. The default ACL model assigns per-project
  permissions to users/groups:

  | Action | Requires |
  |--------|----------|
  | read / checkout / history / diff | READER |
  | commit / update / sync | WRITER |
  | share / delete / manage permissions | ADMIN |

- Permissions are stored server-side and administered by project admins.

---

## 11. Repository Mining / Data Extraction

Because the full operation history is retained, the server supports **batch mining**
over stored change packages for analytics. A key derived artifact is the
**update event**: a client update records its base and target versions, letting the
miner reconstruct, for any commit, the incoming changes it was merged against.

```mermaid
graph LR
    v4 --> v5 --> v6 --> v7 --> v8
    subgraph cp[Change Packages]
      c5[5to6] ; c6[6to7] ; c7[7to8]
    end
    UE[UpdateEvent<br/>base=v5, target=v7] -.contained in.-> v8
    UE -->|incoming: 5to6 + 6to7| ANALYSIS
    v8 -->|local: 7to8| ANALYSIS[Conflict / metric analysis]
```

Mining runs post-mortem in a batch fashion and can, for example, replay any
conflict-detection strategy across history to measure conflicting-commit ratios and
conflict sizes — the methodology used to validate the fine-grained strategy.

---

## 12. Persistence

**Primary design — change-package log + snapshots.** The server stores, per
project history:

- an append-only ordered log of **change packages** (one per version) with their
  log messages, and
- **full-state snapshots** at v0, every *N* versions, and at branch points.

Any version is materialized by loading the nearest ancestor snapshot and replaying
change packages forward. This keeps storage compact, makes commits cheap (append
only), and bounds checkout/resolve cost via snapshot spacing. Snapshot loading
routes through Cambium's `UpgradingResourceSet` (§13.4), so a snapshot serialized
against an older metamodel version is transparently upgraded to the current version
on resolve/checkout.

**Extension point — database-backed store.** The persistence layer is an interface;
an alternative implementation may store versions, change packages, and operations
in a relational or document **database**. This benefits queryability and the
repository-mining feature (indexed queries over operations/authors/time) at the
cost of a schema mapping. The versioning engine depends only on the persistence
interface, so the backend is swappable.

```mermaid
classDiagram
    class PersistenceProvider {
        <<interface>>
        +append(version, changePackage) void
        +writeSnapshot(version, state) void
        +load(versionId) Version
        +resolveState(versionId) Project
        +query(criteria) Result
    }
    class FileChangePackageStore
    class DatabaseStore
    PersistenceProvider <|.. FileChangePackageStore
    PersistenceProvider <|.. DatabaseStore
    note for FileChangePackageStore "Primary: change-package log + periodic snapshots"
    note for DatabaseStore "Extension: relational/document DB for mining & queries"
```

---

## 13. Operations & Administration

Running and managing the repository is a first-class concern. Three principles
apply throughout: **delegate where possible** (identity lives in LDAP, §10),
**expose administration as an authorized, pluggable service** rather than a
separate god-mode, and **audit every privileged action**.

### 13.1 Administration architecture

Administration is an `ADMIN`-gated service surface (§10) reachable through three
tiers: a boot-time **config file** (restart-only settings), an **`AdminService`
API** exposed via both a **CLI** and a **console UI**, and **delegation** to
external systems (LDAP, backup/monitoring tooling). Every `AdminService` call is
recorded in an append-only **audit log**.

```mermaid
graph TB
    subgraph Interfaces
      CFG[Config file<br/>restart-only settings]
      CLI[Admin CLI]
      CON[Admin Console UI]
    end
    subgraph AdminService["AdminService — ADMIN-gated, audited"]
      PROJ[Project admin]
      ACL[Access-control admin]
      HIST[History / branch / retention]
      OPS[Ops: sessions, locks, snapshots, backup]
      MIG[Metamodel evolution / migration]
    end
    AUD[(Audit log<br/>append-only)]
    LDAP[(LDAP / external tooling)]
    CFG --> AdminService
    CLI --> AdminService
    CON --> AdminService
    AdminService --> AUD
    AdminService --> VCS[Versioning Engine]
    AdminService --> PERS[Persistence]
    AdminService --> AUTHZ[Authorization strategy]
    AdminService -. delegate .-> LDAP
```

Two operator roles are distinguished: **project-admin** (`ADMIN` on a project —
manage its ACLs, branches, retention) and a higher **server-operator** role for
server lifecycle, configuration, and cross-project maintenance.

### 13.2 Administrative features (content, access, history)

| Feature | Options | Considerations |
|---------|---------|----------------|
| **Project administration** | Create / rename / delete / list; per-project metadata | Delete is destructive → prefer **soft-delete + retention window**; requires project lock; audited. |
| **Access-control administration** | Assign ACL roles per project (reader/writer/admin, §10); map to LDAP groups | Group-based vs per-user grants; effective-permission preview; when changes take effect (next session vs immediate). |
| **User / group management** | (a) delegate fully to LDAP; (b) internal store; (c) hybrid (LDAP identity + internal roles) | Recommend (a)/(c) — don't reinvent identity; internal store only for roles LDAP can't express. |
| **History / branch administration** | List / rename / delete branches; tag versions; set **retention policy** | Pruning versions must not orphan `previous`/`mergedFrom` links — prune from branch tips or re-snapshot then truncate. |
| **Import / export** | Dump / load a project (state + history) | Portable format = change-package log + snapshots; preserve version-tree fidelity on re-import. |
| **Quotas** | Per-user / per-project storage or version-count limits | Enforced at commit; needs storage accounting from persistence. |

Retention and quota behavior are pluggable policies (`RetentionPolicy`,
`QuotaPolicy`).

### 13.3 Operational features (running the server)

| Feature | Options | Considerations |
|---------|---------|----------------|
| **Configuration** | Startup config + env overrides: transport, persistence backend, snapshot interval, conflict/auth strategies | Which settings are **hot-reloadable** (strategy swaps, §8.3/§15) vs restart-only (transport, persistence). |
| **Server lifecycle** | Start / stop / status; **graceful drain** (finish in-flight commits, reject new) | Shutdown must release `sync` locks and flush pending snapshots. |
| **Persistence maintenance** | Snapshot re-spacing; **change-package compaction / GC**; orphan cleanup | Online (incremental) vs offline (quiesced); compaction must preserve materializability of every retained version (§6.2). |
| **Backup & restore** | Cold (stop + copy) vs online snapshot-consistent backup; point-in-time restore | Consistency across change-package log + snapshots; test the restore path; ties to import/export. |
| **Monitoring & health** | Health/readiness endpoint; metrics (commits/s, active sessions, conflict rate, storage growth, lock waits) | Live metrics separate from analytical metrics (reuse mining plumbing, §11). |
| **Logging & audit** | Structured operational log + separate **append-only audit log** of privileged actions | Audit is distinct from the model change log (§4.3); tamper-evident and queryable. |
| **Session & lock management** | List active sessions; force-logout; view / **break stale `sync` locks** (§7.3) | Only break a lock after client-timeout to avoid corrupting an in-flight `sync`; audited. |
| **Security operations** | TLS, credential/secret handling, cert rotation, LDAP connection config | Config-only surface; never in PR-visible artifacts. |
| **Scaling / HA** | Single-node (default) → read replicas → clustered write on shared persistence | Optimistic commit (§7.1) scales in clients on one node; multi-writer version-tree coordination is a **later extension** (v1 non-goal). |

### 13.4 Metamodel evolution & model migration (Cambium)

Stored models evolve: when the Ecore **metamodel** changes across releases
(attributes renamed/added/removed, classes restructured), previously stored
instances become invalid against the newer metamodel. EMFStore-NG delegates model
upgrade to the **Cambium** framework (the `com.humanfactor.emf.emodel` / EModel
engine — <https://github.com/sdybiec/EMF-Model-Evolution>), which migrates old
instances up to the current version by **chaining one-step, delta-only migrators**
along an explicit linear lineage.

**Why Cambium fits.** It is the concrete engine behind the `MigrationStrategy`
extension point (§15). Its model is a natural match for a repository:

- **`EModelEvolution`** — a declarative record of the whole evolution history of a
  model family (every `EModel` version, its dependent EPackages, its content type,
  and the `Migrator` to its successor). This **is** the "versioned metamodel
  registry" the server needs — no separate mechanism.
- **Version-stamped content types (the identity triangle).** Each version's root
  `nsURI` embeds its version (e.g. `http://…/RML/1.4.0`) and maps 1:1:1 to a content
  type and an `EModel`. Because a stored snapshot's serialized bytes carry that
  content type, **detecting the content type *is* detecting the metamodel version** —
  so EMFStore knows which metamodel version each stored version was recorded
  against, for free, from the data itself.
- **Delta-only migrators (`VersionCopier`).** A migration author codes only the
  differences between adjacent versions (`getMatchingTargetEClass` /
  `getMatchingTargetEStructuralFeature` / `finalize`); everything unchanged is copied
  automatically.

**Constraints inherited from Cambium**: upgrade is **forward-only** (no downgrade;
saves always write the newest format), the metamodel lineage is a **strict linear
chain** (no branching — orthogonal to EMFStore's *model-version* branches, §6.2),
delta logic is authored (no automatic inference), and the engine requires **JDK 17+**.

#### Integration points

```mermaid
graph TD
    subgraph EMFStore Server
      RES[resolve / checkout a version] --> SNAP[load snapshot bytes]
      SNAP --> URS[Cambium UpgradingResourceSet<br/>transparent read-through upgrade]
      URS --> CUR[current-metamodel EObject]
      CUR --> REPLAY[replay change packages<br/>recorded against current metamodel]
      ADMIN[AdminService: migrate project] --> BULK[Cambium BatchUpgradeCli /<br/>emodel:batch-upgrade]
      BULK --> REBASE[re-baseline: write fresh<br/>current-format snapshot]
    end
    EVO[(EModelEvolution<br/>version lineage + migrators)] -.drives.-> URS
    EVO -.drives.-> BULK
```

- **Persistence / checkout (on-load).** Snapshot loading (§12) routes through
  Cambium's **`UpgradingResourceSet`**, so resolving or checking out an old version
  transparently yields the current metamodel version with no caller changes. This is
  the low-friction default.
- **Bulk migration (server-side).** An `AdminService` operation runs Cambium's
  **`BatchUpgradeCli`** (or the `emodel:batch-upgrade` goal) under **maintenance
  mode** to convert all of a project's snapshots to the newest format at once.

#### What to migrate — two options

Cambium upgrades **model instances (snapshots)**; it does not, by itself, rewrite
the **operation objects** in change packages, which reference old feature/class
identity. Hence:

- **Snapshot upgrade + re-baseline (default).** Upgrade the current-state snapshot
  via Cambium, write a fresh snapshot in the new metamodel's content type, and treat
  pre-migration change packages as **read-only history** (retained for audit but no
  longer replayable; prune per `RetentionPolicy`, §13.2). Simple and robust; loses
  fine-grained replay of pre-migration versions.
- **Full operation-history migration (advanced).** Keep every version materializable
  by also rewriting the stored operations, reusing Cambium's per-step delta mappings.
  Full fidelity, significantly more complex, opt-in — specified in **§13.5**.

Both run under **maintenance mode** (project quiesced/locked) and are selected via
the pluggable **`MigrationStrategy`**, whose default binds to Cambium
(`EModelEvolution` lineage + `UpgradingResourceSet` / `BatchUpgradeCli`).

### 13.5 Operation-history migration (full-fidelity)

The default of §13.4 upgrades snapshots and re-baselines, dropping fine-grained
replay of pre-migration versions. When history **must stay fully replayable** across
a metamodel change (audit, diffing old versions, blame), the stored **operations**
themselves are migrated. This is **opt-in** (`MigrationStrategy = FullHistory`)
because it is expensive and not always losslessly possible.

**Why it is a separate problem.** Cambium migrates model *instances* (snapshots);
change packages hold `AbstractOperation` records (§4.2) that reference **metamodel
identity** — `featureName`, the `EClass` of embedded created/deleted elements, and
metamodel-typed attribute values. A rename/retype/move at the metamodel level makes
those operations non-applicable under the new metamodel until rewritten.

**Key enablers.** Two properties make it tractable:
1. **Stable `ModelElementId`s.** Element identity is preserved across migration
   (§4.1), so every reference *by id* survives untouched — only feature/class/value
   identity needs remapping.
2. **Reuse of Cambium's delta maps.** The migrator author already encodes the
   per-step deltas in the `VersionCopier` hooks (`getMatchingTargetEClass`,
   `getMatchingTargetEStructuralFeature`, metadata extractor, `finalize`). The
   `OperationMigrator` consumes the **same** maps, so the rename/move/retype logic is
   authored once and applied to both instances and operations.

#### Per-operation transformation

An `OperationMigrator` walks each change package and rewrites every operation for
one lineage step, using the step's delta maps:

| Operation (§4.2) | Transformation |
|------------------|----------------|
| **AttributeOperation** | Remap `featureName` via `getMatchingTargetEStructuralFeature`; convert `oldValue`/`newValue` if the attribute datatype changed; **drop** (→ warning) if the feature was removed. |
| **SingleReferenceOperation** | Remap `featureName`; `oldValue`/`newValue` are `ModelElementId`s → **unchanged**; drop if the reference was removed. |
| **MultiReferenceOperation / MReferenceMoveOperation** | Remap `featureName`; `values` are `ModelElementId`s → unchanged; carry `index`/`isAdd`; honor changed `oppositeFeature`/`bidirectional`. |
| **CreateDeleteOperation** | The embedded created/deleted element is a full instance subtree → migrate it with Cambium's `VersionCopier` (`EClass` remap + `finalize`); `ModelElementId`s preserved. |
| **CompositeOperation** | Recurse into `subOperations`; a composite survives if any sub-operation survives. |

```text
OperationMigrator.migrateChangePackage(cp, step):        # step = one lineage hop
    out = []
    for op in cp.operations:
        m = migrateOp(op, step.deltaMaps)                 # same maps as VersionCopier
        if m != DROP: out.append(m)
        else: problems.record(op)                         # collected, not fatal
    return canonize(out)                                  # §5.3 — collapse now-inert ops

migrateOp(op, maps):
    switch type(op):
      Composite         -> op.subOps = [migrateOp(s,maps) for s]; drop if all dropped
      CreateDelete      -> op.element = versionCopier.copy(op.element)   # instance migration
      FeatureOperation  -> f = maps.feature(op.featureName)
                           if f == null: return DROP                      # feature removed
                           op.featureName = f.name
                           if op is Attribute: op.oldValue/newValue = convert(f, …)
      # reference values are ModelElementIds → identity-stable, untouched
```

Migrated operations must still satisfy the `apply` / `reverse` / `canonize`
contracts (§4.2) under the **new** metamodel; canonization (§5.3) then removes
operations rendered inert by the migration.

#### Verification — the commute property

Full-fidelity migration is correct iff, for **every** retained version *v*, the two
paths to *v*'s new-metamodel state agree:

```mermaid
graph LR
    subgraph old["old metamodel"]
      SB0["base snapshot (old)"] -->|replay old CPs base..v| SV0["state@v (old)"]
    end
    subgraph new["new metamodel"]
      SB1["base snapshot (new)"] -->|replay migrated CPs base..v| SV1["state@v (new)"]
    end
    SB0 -->|Cambium upgrade| SB1
    SV0 -->|Cambium upgrade| SVchk["state@v (new)"]
    SV1 -. must equal .- SVchk
```

- **Path A** — materialize *v* under the old metamodel, then Cambium-upgrade the
  instance.
- **Path B** — replay the *migrated* change packages onto the migrated base snapshot.

The migration verifier checks A ≡ B at each snapshotted version (and samples others).
A mismatch aborts the migration in maintenance mode, before anything is committed.

#### Losslessness limits & partial fidelity

Some evolutions cannot be losslessly expressed on operations:

- **Feature removed** — operations on it become no-ops (dropped; warned).
- **Class split/merge** — a target element/feature maps to *many* or *none*; requires
  author-supplied semantics in `finalize`, and may be undecidable for a bare
  attribute-set recorded long ago.
- **New required feature** — has no source value in old operations; only a default
  can be supplied, not the original intent.

When a step is not losslessly migratable, the strategy degrades to **partial
fidelity**: migrate history back only to the earliest cleanly-migratable version and
**re-baseline** everything older (§13.4 default) — with the cut-over version and the
dropped operations recorded in the audit log.

#### Process

Runs under **maintenance mode** (project quiesced/locked), and is **idempotent and
resumable** (checkpoint per lineage step / per version):

1. Migrate the base snapshot via Cambium (§13.4).
2. For each lineage step, run `OperationMigrator` over every affected change package.
3. Re-snapshot at the current snapshot spacing (§6.2) in the new content type.
4. Run the commute verifier; abort-and-roll-back on mismatch.
5. Record cut-over version, dropped operations, and problems to the audit log.

`OperationMigrator` is a pluggable extension point (§15), paired with — and sharing
the delta maps of — the Cambium `VersionCopier` for the same step.

### 13.6 Cross-cutting considerations

- **Authorization** — admin ops require `ADMIN`; lifecycle/config/cross-project
  maintenance require the higher **server-operator** role.
- **Auditability** — every privileged action logs actor / time / target, reusing
  the accounting pattern of §4.3.
- **Destructive-op safety** — delete project, purge history, break lock, quota
  purge: require confirmation, prefer soft-delete + retention, always audited.
- **Online vs offline** — compaction, restore, and metamodel migration may need a
  quiesced server or per-project lock via **maintenance mode**.
- **Extensibility** — `AdminService`, `RetentionPolicy`, `QuotaPolicy`,
  `MigrationStrategy`, and `OperationMigrator` are pluggable, consistent with §15.

---

## 14. Non-Functional Requirements

| Concern | Requirement |
|---------|-------------|
| **Consistency** | Server and all clients converge to identical state. Non-conflicting operations are order-independent (conditional associativity), so commit-order differences between client and server do not diverge state. |
| **Correctness** | Conflict detection admits false positives but **no false negatives**. Merges never yield invalid serialization or dangling links (containment-tree invariant preserved). |
| **Scalability** | Optimistic `commit`/`update` require no locks and no constant connection; scales in number of clients. `sync` locking is opt-in and short-lived. |
| **Performance** | Conflict detection uses conservative approximations, not exhaustive pairwise application. Snapshot spacing bounds version-resolve cost. Expensive integrity (soft) conflicts computed asynchronously server-side. |
| **Offline** | Clients fully functional while disconnected; reconcile on reconnect. |
| **Extensibility** | Conflict detection, merge, authentication, authorization, persistence are runtime-replaceable strategies. |
| **Auditability** | Every version carries author, timestamp, and log message; full fine-grained history retained. |

---

## 15. Extension Points (Summary)

| Extension point | Interface | Default |
|-----------------|-----------|---------|
| Change recording | `ChangeRecorder` | `NotificationChangeRecorder` (opt-in `TransactionalChangeRecorder`, EMF Transaction) |
| Conflict detection | `ConflictDetectionStrategy` | `FineGrainedCDStrategy` |
| Merge / decision building | driven by strategy + `Merger` | two-phase interactive |
| Headless merge (non-interactive clients) | `HeadlessMergePolicy` | abort on hard conflict |
| Client frontend | frontend over Client Core SDK | Eclipse RCP UI |
| Service transport / gateway | service interface binding | native protocol (opt-in REST/JSON gateway) |
| Authentication | `AuthenticationStrategy` | LDAP |
| Authorization | `AuthorizationStrategy` | ACL |
| Persistence | `PersistenceProvider` | change-package log + snapshots |
| Soft-conflict / integrity checks | EMF Validation constraints | meta-model constraints |
| Administration | `AdminService` | CLI + console over ADMIN-gated API |
| History retention | `RetentionPolicy` | keep-all |
| Quotas | `QuotaPolicy` | unlimited |
| Metamodel migration | `MigrationStrategy` | Cambium (`EModelEvolution` + `UpgradingResourceSet` / `BatchUpgradeCli`), snapshot upgrade + re-baseline |
| Operation-history migration (full-fidelity, §13.5) | `OperationMigrator` | reuse Cambium `VersionCopier` delta maps; opt-in |

---

## 16. Implementation Plan

Phased, each phase independently testable. Earlier phases are prerequisites for
later ones. **Phases 1, 3, 4, and 5 together constitute the headless
Client Core SDK (§3.2)**; frontends (RCP, CLI, web) build on it.

### Phase 0 — Foundations
1. Define the operation metamodel (Ecore): `AbstractOperation` hierarchy (§4.2),
   `ModelElementId`, `ChangePackage`, `Version`, `Branch`, `LogMessage`, `Snapshot`.
2. Implement `apply` / `reverse` / `canonize` for every operation type; unit-test
   reverse-determinism and cancellation axioms.

### Phase 1 — Client change tracking (Core SDK)
3. `ChangeRecorder` SPI (§5.4); default `NotificationChangeRecorder`:
   EMF notification adapter → primitive operations.
4. Command-stack listener → composite grouping (default backend).
5. ProjectSpace: pending-operation list, base version, canonization on the log.
6. Opt-in `TransactionalChangeRecorder` (EMF Transaction): batched
   transaction-boundary recording, transaction = composite (§5.4).

### Phase 2 — Server versioning & persistence
7. `PersistenceProvider` interface + primary change-package/snapshot backend.
8. Versioning engine: append version, branch, materialize version (snapshot +
   replay), snapshot-spacing policy.
9. Service interface skeleton: share, checkout, history, resolve, getChanges.

### Phase 3 — Synchronization (Core SDK)
10. `commit` with optimistic base-version check + rejection path.
11. `update` fetch + apply (no-pending fast path).
12. `sync` with project locking.
13. Offline record/reconcile flow.

### Phase 4 — Conflict detection (Core SDK)
14. `ConflictDetectionStrategy` interface + `ConflictDetector` context + config.
15. `AlwaysTrueCDStrategy` (baseline) and `FineGrainedCDStrategy` (§8.4).
16. Severity levels (hard/soft); reference-index tables; `requires`/`conflicts`
    transitive-closure computation.

### Phase 5 — Merging (Core SDK + RCP frontend)
17. Decision builder from conflict/requires closures.
18. Rerecording (re-apply merged ops on workspace).
19. `HeadlessMergePolicy` SPI (§3.2) for non-interactive clients; default
    *abort on hard conflict*.
20. Eclipse RCP merge UI (reference frontend).

### Phase 6 — Security
21. `AuthenticationStrategy` + LDAP default; session management.
22. `AuthorizationStrategy` + ACL default; per-project permissions; guard all
    service calls.

### Phase 7 — History UI, soft-conflict server, mining
23. History browser (version tree, branches, change logs, diffs).
24. Async server-side model-integrity (EMF Validation) soft-conflict computation.
25. Repository-mining batch API (update-event reconstruction, metrics).

### Phase 8 — Operations & administration (§13)
26. `AdminService` (ADMIN-gated, audited) + CLI + console UI; server-operator role.
27. Project/ACL admin; `RetentionPolicy` and `QuotaPolicy` for history and storage.
28. Ops: config (hot vs restart-only), graceful drain, session & stale-lock
    management, health/metrics endpoint, audit log.
29. Persistence maintenance: snapshot re-spacing, change-package compaction/GC,
    backup & point-in-time restore, maintenance mode.
30. Metamodel evolution via **Cambium** (§13.4): wire `EModelEvolution` lineage +
    migrators; route snapshot load through `UpgradingResourceSet`; `AdminService`
    bulk upgrade (`BatchUpgradeCli`) under maintenance mode; `MigrationStrategy`
    default = snapshot upgrade + re-baseline; optional full-fidelity
    `OperationMigrator` (§13.5) reusing `VersionCopier` delta maps + commute verifier.

### Phase 9 — Client frontends beyond RCP (§3.2)
31. **CLI client** (Tier A) over the Core SDK: share/checkout/commit/update/sync/
    history/branch; uses `HeadlessMergePolicy`.
32. **REST/JSON gateway** over the service interface (enables Tiers B/C).
33. **Web console** (Tier C): read-only history/diff + `AdminService` over the gateway.
34. **Web editing client** (Tier B, extension): server-hosted EMF edit session;
    no offline.

### Phase 10 — Extension & hardening
35. Database-backed `PersistenceProvider` (extension point).
36. Documentation of custom-strategy SPIs; end-to-end multi-client tests
    (concurrent commit, offline merge, branch/merge, permission enforcement,
    admin/retention/migration flows, CLI & gateway clients).

---

## Appendix A — Conflict/Requires Cheat Sheet

- **Delete vs anything on that element** → hard conflict.
- **Two single-valued sets (attr / single-ref) same feature, different value** → hard.
- **add x vs remove x (same element target)** → hard; **two removes / remove+move** → none.
- **Ordering-only differences on multi-references** → soft (auto-merge + warn).
- **Meta-model constraint violation** → soft (async, server-side).
- **op on element** *requires* **that element's create**; **remove(x)** *requires* a
  prior **add(x)** with overlapping values.
- Composite conflicts/requires iff **any** contained op does.

---

## Appendix B — Worked Migration Example (Phase 8 fixture)

A concrete metamodel evolution traced through **both** a snapshot (§13.4) and its
change packages (§13.5), ending in the commute check. It mixes a **lossless rename**
with an **extract-class (class split)** — the case that needs `finalize` semantics —
and is intended as a validation fixture for Phase 8 (§16).

### B.1 Metamodel evolution `1.0.0 → 1.1.0`

```mermaid
classDiagram
    direction LR
    class Book_v1 {
        title : EString
        author : EString
    }
    class Book_v11 {
        name : EString
    }
    class Author_v11 {
        name : EString
    }
    Book_v11 --> Author_v11 : writtenBy (containment)
```

Two deltas:
1. **Rename** `Book.title` → `Book.name`.
2. **Extract class** `Book.author : EString` → new class `Author { name }`, contained
   via `Book.writtenBy : Author` (a class split).

Delta maps authored once in the Cambium `VersionCopier` (reused by the
`OperationMigrator`, §13.5):

| Source (v1.0.0) | Target (v1.1.0) | Handled by |
|-----------------|-----------------|-----------|
| `Book.title` | `Book.name` | `getMatchingTargetEStructuralFeature` (rename) |
| `Book` | `Book` | `getMatchingTargetEClass` (unchanged) |
| `Book.author` | *(no direct match)* → `Author.name` via `writtenBy` | `finalize` (extract) |

**Determinism invariant.** The extracted `Author`'s `ModelElementId` is derived
deterministically from its owner — `authorId(b) = id(b)+"/writtenBy"` — so snapshot
migration and operation migration mint the **same** id (required for commute, §13.5).

### B.2 History under the old metamodel (v1.0.0)

Two commits produce versions v1 and v2 (ids: book `b1`):

| Version | Change package (operations) |
|---------|-----------------------------|
| v0→**v1** | `Create(b1: Book)` · `Attr(b1, title: ∅→"EMF")` · `Attr(b1, author: ∅→"Ed")` |
| v1→**v2** | `Attr(b1, title: "EMF"→"EMF, 2nd ed")` · `Attr(b1, author: "Ed"→"Ed Merks")` |

Old-metamodel state @v2: `Book b1 { title:"EMF, 2nd ed", author:"Ed Merks" }`.

### B.3 Path A — snapshot migration (Cambium, §13.4)

Cambium's `UpgradingResourceSet` upgrades the **state@v2** instance; `finalize`
extracts the author:

```
Book b1 { name:"EMF, 2nd ed", writtenBy: Author a1 { name:"Ed Merks" } }
   where a1.id = authorId(b1)
```

### B.4 Path B — operation-history migration (`OperationMigrator`, §13.5)

Each change package is rewritten step-by-step. Feature renames remap in place;
the extracted `author` set **expands** into create + attribute + containment ops:

| Original op | Migrated op(s) |
|-------------|----------------|
| `Create(b1: Book)` | `Create(b1: Book)` *(class unchanged)* |
| `Attr(b1, title: ∅→"EMF")` | `Attr(b1, name: ∅→"EMF")` *(rename)* |
| `Attr(b1, author: ∅→"Ed")` | `Create(a1: Author)` · `Attr(a1, name: ∅→"Ed")` · `SingleRef(b1, writtenBy: ∅→a1)` |
| `Attr(b1, title: "EMF"→"EMF, 2nd ed")` | `Attr(b1, name: "EMF"→"EMF, 2nd ed")` *(rename)* |
| `Attr(b1, author: "Ed"→"Ed Merks")` | `Attr(a1, name: "Ed"→"Ed Merks")` *(a1 already exists → **update, not re-create**)* |

**Context-dependence** (mirrors rerecording, §9.2): the *first* `author` set creates
`a1` (via the deterministic id); the *second* recognizes `a1` already exists and only
updates `Author.name`. The migrator tracks minted ids across the change-package
sequence.

Replaying the migrated change packages onto the migrated base (empty v0):

```
after v0→v1 : Book b1 { name:"EMF",         writtenBy: a1 { name:"Ed" } }
after v1→v2 : Book b1 { name:"EMF, 2nd ed",  writtenBy: a1 { name:"Ed Merks" } }
```

### B.5 Commute check (§13.5)

```mermaid
graph LR
    A["state@v2 old<br/>author = Ed Merks"] -->|"Cambium upgrade (Path A)"| PA["Book.name + writtenBy a1.name = Ed Merks"]
    B["migrated base v0 new"] -->|"replay migrated CPs (Path B)"| PB["Book.name + writtenBy a1.name = Ed Merks"]
    PA -. "equal: same values, same a1.id" .- PB
```

Path A ≡ Path B — identical structure **and** identical `a1.id` (thanks to the
deterministic-id invariant). The migration verifier confirms this at v2 (a
snapshotted version); full-fidelity migration is accepted.

### B.6 What this fixture exercises

- Lossless attribute **rename** (`title→name`) — pure feature remap.
- **Extract class** — one operation expanding into `Create` + `Attr` + containment
  `SingleRef`, needing `finalize` semantics.
- **Deterministic id** generation as the precondition for commute.
- **Context-dependence** across the change-package sequence (create-once, then update).
- The **commute verifier** as the acceptance test.

A negative variant — e.g. *drop* `Book.author` with no replacement — should instead
exercise the §13.5 **partial-fidelity fallback**: the `author` operations are dropped
(warned, audited) and versions older than the cut-over are re-baselined.
