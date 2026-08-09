# ADR 0002 — Model-level access control over the project directory hierarchy

- **Status:** Proposed
- **Date:** 2026-08-09
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0001](0001-repository-module-split.md) (the `security` core/server split and the pluggable
  `AuthorizationStrategy` seam this decision extends),
  [authentication-and-access-control.md](../authentication-and-access-control.md) (the two-layer authN/authZ model
  and the `AclStore`/`AuthorizationStrategy` seams), the reserved-structure metamodel (spec §6.1: `Structure`,
  `NodeKind`, `DirNode`)

---

## Context

Today the **project is the unit of authorization**. `SecuredRepositoryService` guards every call as
`guard(sid, projectId, Action)` against `AuthorizationStrategy.authorize(Session, String projectId, Action)`,
backed by an `AclStore` keyed `(projectId, username) → Role`. The vocabulary is deliberately small: `Action ∈
{READ, WRITE, ADMINISTER}` maps to the ranked, cumulative `Role` lattice `ADMIN ⊇ WRITER ⊇ READER`.

A project, however, is not a single model. It holds **many models organized in a hierarchical directory**: the
reserved-structure metamodel (spec §6.1) stores folders and models as ordinary `ModelElement`s hanging off the
well-known `Structure.STRUCTURE_ROOT`, linked by `container`/`contents`, each carrying a `name`. A client sees
them as `DirNode(ModelElementId id, String name, NodeKind kind ∈ {FOLDER, MODEL}, String path)`. A "model" is
therefore **a subtree of the versioned model graph**, not a storage or transport unit.

We want access control at model granularity — "Alice may edit `/payments/ledger` but only read
`/hr/org-chart`," "the `/vendor/*` folder is read-only to everyone but its owners" — without splitting every such
boundary into a separate project.

Four facts frame the decision, and two of them are the hard part:

1. **Enforcement granularity ≠ transport granularity.** `checkout(sid, projectId)` returns the **whole** project
   graph; `commit(sid, projectId, branch, base, ChangePackage, …)` applies a flat `List<AbstractOperation>` that
   may touch elements **anywhere** in the project. A per-model decision has to be made *inside* an operation that
   is currently project-atomic.

2. **The resource being protected is versioned, branchy data.** The directory tree is model content: a node
   exists on one branch and not another, moves between folders across versions, and looks different under a
   historical `checkoutVersion`. Any ACL scheme must define *which version of the tree* a decision resolves
   against, and where the ACL itself lives relative to that content.

3. **Each operation already names its target.** `AbstractOperation.modelElementId()` returns the element it
   targets, and composite operations expose `subOperations()`. So an operation **can** be mapped to the model
   subtree it touches — by resolving the target element up its `container` chain to the owning `MODEL` node.

4. **The seam is already pluggable and already split.** ADR 0001 left `AuthorizationStrategy`/`AclStore` as
   neutral core interfaces with in-memory defaults, infrastructure impls in `security.server` (`JdbcAclStore`),
   and a composition-root injection point (`ServerLauncher.launch(config, dataSource, authorization)`). Extending
   authorization is a **new implementation behind an existing seam**, not a redesign of the call path.

## Decision

Introduce **optional, per-project, hierarchical model-level access control** as an extension of the existing
authorization seam — not a replacement for project-level ACLs, and off by default so a project with no
model-level grants behaves exactly as today.

### 1. The subject of a decision gains a node dimension; the vocabulary does not

`Role` and `Action` are unchanged. Only the *subject* of an authorization check grows from `(projectId)` to
`(projectId, nodeId)`, where `nodeId` is the `ModelElementId` of a folder or model node in the reserved
structure. The effective role at a node is resolved by **walking its `container` ancestry** and taking the
most-specific grant (a grant on the model itself overrides one on its folder, which overrides the project-level
grant, which is the existing behavior at the root). `READER ⊂ WRITER ⊂ ADMIN` still holds at every node.

### 2. Bind grants to the stable node id, not the path

An ACL entry attaches to a node's `ModelElementId`, never to its `path` string. Paths change on rename/move;
id-binding keeps access from silently re-scoping when a model is dragged into another folder. The price is that
inheritance is *resolved*, not *stored*: the check walks the ancestry chain at decision time against a specific
structure snapshot (see §4). A move therefore changes a model's inherited grants deliberately (it now lives under
a different folder's ACL), while its **own** explicit grants travel with it.

### 3. Model-level ACLs are control-plane metadata, not versioned content

The grants live beside the existing project ACLs — a generalized store keyed `(projectId, nodeId, username) →
Role` — **not** inside the versioned model graph and **not** branched. A decision resolves *ancestry* against the
structure of the version/base being operated on (§4), but the *grants themselves* are version-independent. This
avoids giving every branch and every historical checkout its own ACL, and keeps "who may touch this model" a
single administrative fact rather than a per-version one. Reading the history of a now-restricted model is
governed by the model's **current** ACL.

### 4. Enforcement, phased — write first, then scoped read

- **Phase A — model-ownership resolver (the load-bearing primitive).** A pure, well-tested function
  `ModelElementId → owning MODEL node`, resolving a target element up its `container` chain in a resolved
  `Project`. Everything else depends on it; it is useful regardless of which policy is chosen.
- **Phase B — write-side enforcement, all-or-nothing.** On `commit`, partition the `ChangePackage` by the owning
  model of each operation (and its `subOperations()`), resolve the caller's effective role at each, and require
  `WRITE` at **every** touched model or reject the whole commit. All-or-nothing preserves the existing atomic,
  optimistic-concurrency commit contract (and its idempotency-token semantics); partial-apply is explicitly **not**
  attempted. Structural operations (creating, moving, deleting nodes in the reserved structure) require the role
  on the **target folder**. This phase delivers the headline capability — fine-grained *write* control — while
  read stays project-scoped, a coherent "coarse read, fine write" interim.
- **Phase C — scoped checkout for fine-grained read.** Make `READ` model-level by returning a **filtered
  snapshot** containing only the subtrees the caller may read, built on the existing streaming-snapshot path. This
  is the larger lift (it raises cross-model reference dangling and partial-tree client rendering, §Consequences)
  and is deliberately sequenced after write.

### 5. Storage and fleet consistency mirror the existing seam

Generalize `AclStore` to a `ResourceAclStore` (`roleOf(projectId, nodeId, username)` / `put` / `remove` /
`grantsFor(projectId, nodeId)`), with the project-level store as the `nodeId = STRUCTURE_ROOT` special case so
existing behavior is literally the root of the new one. Provide an in-memory default in core and a fleet-shared
`JdbcResourceAclStore` in `security.server`, exactly as `JdbcAclStore` does today. Because the check now runs
**per operation** rather than once per request, ancestry resolution and grant lookup are cached against the
resolved structure for the duration of a commit/checkout.

### 6. Default posture and delegation

Model-level ACLs are **opt-in per project**. With none set, every node inherits the project role and the system is
behaviorally identical to today. Project `ADMIN` may grant at any node; a per-folder `ADMIN` may delegate within
its subtree. The `share`-time `grantOwner` still grants project `ADMIN` (root), from which all inheritance flows.

This lands as a new `AuthorizationStrategy` implementation wired at the composition root — the coarse
`AclAuthorizationStrategy` remains the default; deployments opt into the hierarchical one.

## Options considered

- **A — Project is the only boundary (status quo); split for isolation.** If two model sets need different
  access, put them in different projects. Cheapest, and already consistent with backup, GC, quota, and the
  operator tier all being project-scoped. **Kept as the sanctioned answer when the real need is *isolation*** — a
  shared directory that people navigate as one tree, or cross-model refactors you want in one project, is exactly
  what it cannot express, and is the case this ADR addresses.
- **B — Path-based ACLs (filesystem-style), bound to the `path` string.** Intuitive, but the grant silently
  follows or breaks on rename/move, and `path` is a derived view of `container`/`name`. **Rejected** in favor of
  id-binding (§2).
- **C — Hierarchical id-based ACLs with resolved inheritance.** **Chosen** (§1–§2): stable under reorganization,
  expresses the folder-inheritance mental model users expect, and reuses `Role`/`Action` unchanged.
- **D — Label / attribute-based (ABAC) grants.** Tag nodes (classification, owning team, sensitivity) and grant
  against predicates rather than tree position; survives reorg and expresses cross-cutting policy. **Deferred as a
  complementary overlay** — it composes with C behind the same `AuthorizationStrategy` seam and can be added later
  without disturbing the tree model.
- **E — Version the ACLs with the content (branch/version-scoped grants).** Most precise, but multiplies every
  grant by branches and history and entangles administration with merge. **Rejected** for control-plane metadata
  keyed by stable id (§3).
- **Enforcement: partial-apply commit** (accept the allowed operations, drop the denied ones). **Rejected** — it
  breaks commit atomicity and the optimistic-concurrency/idempotency contract; all-or-nothing per commit is the
  default (§4B).
- **Enforcement: full scoped checkout first.** **Rejected as the starting point** — it is the larger lift and read
  is the lower-value half; write-first delivers the capability sooner (§4).

## Consequences

**Positive**
- Fine-grained *write* control (Phase B) without splitting a shared project, reusing the existing `Role`/`Action`
  vocabulary and commit contract.
- Grants are stable under rename/move (id-binding) and administratively simple (one ACL per node, not per
  version).
- Slots behind the pluggable `AuthorizationStrategy`; the default path and every project with no model-level
  grants are unchanged, so adoption is opt-in and reversible.

**Negative / costs**
- The authorization check moves from **once per request** to **once per operation** on the write path; ancestry
  resolution and grant lookup must be cached against the resolved structure or commit latency suffers.
- **Cross-model references** are the sharp edge: an element in model A referencing one in model B means a writer
  of A can create an edge into a B they cannot see, and (Phase C) a reader of A may need B to resolve. A referential
  policy across the access boundary must be defined (allow dangling / require read on target / deny).
- **Phase C** hands the client's `DirectoryFacade`, sync, and merge machinery a **partial tree**, which today
  assumes whole-project change sets — a redacted checkout and partially-authorized sync need defined semantics.
- **Discoverability:** denied nodes appearing in listings (403) leak names; filtering them (404-like) prevents
  enumeration but complicates the client's directory view. This is a policy choice the design must pin down.

**Neutral / watch-items**
- **TOCTOU:** because the tree is data, a concurrent move can re-parent a model between the ACL check and the
  commit apply. Bind the decision to the same resolved `expectedBase`/version the operation commits against.
- The operator/admin tier, backup/restore, quota, and GC remain **project/server-scoped** — model-level ACLs do
  not subdivide them, and should not.
- Audit surface grows with per-node grants; the audit sink already records authorization outcomes and extends
  naturally, but grant cardinality (nodes × principals) is a capacity watch-item.

## References

- Authentication & access control: [`docs/authentication-and-access-control.md`](../authentication-and-access-control.md)
  (the `AuthorizationStrategy`/`AclStore` seams, `Role`/`Action`, the project-scoped enforcement point)
- ADR 0001 — the `security` core/server split and the composition-root injection this extends:
  [`0001-repository-module-split.md`](0001-repository-module-split.md)
- Enforcement point: `repository-server` `SecuredRepositoryService` (`guard(sid, projectId, Action)`,
  whole-project `checkout`/`commit`)
- Reserved structure (spec §6.1): `Structure.STRUCTURE_ROOT`, `container`/`contents`/`name`, `NodeKind`,
  `DirNode`; operation targeting: `AbstractOperation.modelElementId()` / `subOperations()`
