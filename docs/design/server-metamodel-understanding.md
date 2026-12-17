# Design note — How far the server should understand the metamodel

*For anyone deciding what the server should do with the metamodels it is given, beyond what it does now.*

**Status:** proposed, 2026-12-10. Nothing here is built. It follows
[metamodel-aware-merging.md](metamodel-aware-merging.md), whose step 1 put structural rules into commit validation
and whose open decisions 1 and 4 (whether the server refuses a broken head, and whether a change records the schema
version it was made under) this note bears on.

The short version: the server already understands metamodels, at its edges and through a neutral projection, and
that boundary is the right one. The recommendation is to make the projection richer and versioned, and to invest in
metamodel evolution, where only the server sees every version; and to keep EMF itself, and anything that executes
rules a metamodel carries, off the commit path.

---

## 1. What the server knows today

- **It stores metamodels as bytes.** A project's `.ecore` is attached with `RepositoryService.uploadMetamodel`
  (ADR 0008's option B(i)), and a server-wide catalog keyed by namespace URI holds shared ones (option B(ii)).
  ADR 0004's original rule was that the server stores schema data opaquely and never parses it.
- **It parses them for one purpose: conformance.** ADR 0019 slice 2 added `EcoreConformance`, which rebuilds a
  validator from the stored bytes, lazily, cached per metamodel id and dropped on re-upload. The validator is
  `SchemaModelValidator` over a `ConformanceSchema`: a neutral, data-only projection of the metamodel. It is the same
  code the browser runs, transpiled (ADR 0019 slice 6), and any client can ask whether a commit would be accepted
  before sending it (`AConformanceDryRunOverHttpTest`).
- **Whether it refuses is a per-project posture.** The default records violations and accepts the commit; refusing
  is opt-in (ADR 0019). Recording runs off the committing thread (slice 5).
- **The projection now carries structure.** Step 1 of `metamodel-aware-merging.md` added containment, opposites,
  uniqueness and feature-map member uniqueness, and the rules that read them, scoped to what a commit touches.
- **It is not only EMF.** ADR 0014 made share and checkout content-type driven and family neutral: EMF, a JSON
  family and Rubric all ride the same server. A model's content type carries its metamodel version, and the
  workbench upgrades an older model on checkout through Cambium (`WorkspaceActions.upgradeOnCheckout`,
  `CambiumUpgradeOnCheckoutOverHttpTest`). **That upgrade runs on the client**, not the server.
- **It does not merge.** Clients merge; the server accepts or refuses a commit against its head.

So the server already "understands" a metamodel in three ways: as bytes it distributes, as a projection it validates
against, and as a version stamp on content. The question is how much further to go.

## 2. Why decide now

Three threads meet here. The desktop client may fetch the schema to check a merge before it touches the user's model
(`metamodel-aware-merging.md`, step 2, "not built"), which only means something if the schema it fetches is the one
the server will judge by, at the version the merge targets. Offline users commit edits recorded weeks earlier, under
whatever metamodel version held then. And every rule added to the projection widens the gap between what the server
enforces and what a client that cannot see that rule will produce.

## 3. The options, in increasing depth

### 3.1 A richer projection, no EMF on the commit path

EMF stays at the edges, where the bytes are parsed into a `ConformanceSchema`; validation runs on the projection.
This is where step 1 went. Step 3 of the merging note adds list order, feature-map groups and conflict keys.

- **For it:** one implementation for the server and the browser; cost follows the commit, not the model; serves every
  content-type family, not only EMF.
- **Against it:** only rules expressible as data. A domain rule ("a loan's due date is after its start date") is out
  of reach.

### 3.2 Declarative constraints in the projection

A small, deliberately limited rule vocabulary carried as data: keyed uniqueness (`KeyedUniquenessConstraint` already
exists, in `repository-core`'s integrity package), value ranges, required combinations, cardinality across features.

- **For it:** keeps every property of 3.1, translatable and shared, and covers most rules teams actually write.
- **Against it:** it is a language, and a language grows. It has to stay small enough to transpile, to scope
  incrementally, and to explain in a refusal.

### 3.3 OCL invariants from the Ecore

Many metamodels already carry OCL. The server could evaluate it with Eclipse OCL over dynamic EMF objects built from
the touched elements.

- **For it:** reuses constraints teams already wrote; no new language.
- **Against it:**
  - The browser cannot run it, so a rule would be enforced for some writers and invisible to others — the divergence
    the shared validator exists to close.
  - An invariant can navigate anywhere, so the incremental scope no longer bounds the cost, and touched elements must
    be materialised as EMF objects per commit.
  - It is tenant-supplied logic on a shared server and needs time and depth limits.

### 3.4 A live EMF model on the server

The server holds each project as EMF objects and gains diagnostics, derived features, opposite maintenance and
containment for free.

- **For it:** the full EMF semantics, in one place.
- **Against it:**
  - Memory: EMF objects are much heavier than neutral elements; a full neutral copy of a 628,146-element model already
    costs about a second (ledger, 2026-12-09).
  - Isolation: EMF's package registry is global, so every tenant needs its own registry and resource set.
  - Code: generated model code means running uploaded Java, which a shared server must not do; dynamic EMF avoids that
    and loses any custom behaviour.
  - It serves Java clients only and abandons the neutral model that the browser, JSON-LD and the non-EMF families
    depend on (ADR 0014).

### 3.5 A server that merges, using the projection

Today a stale commit is refused and the client rebases. With the projection, the server could rebase a stale commit
that has no conflicts, and detect conflicts more precisely: for example reserving both ends of an opposite pair.

- **For it:** fewer round trips for the common case; detection with real metamodel facts instead of inference.
- **Against it:** merge logic in two places, which must agree with the client's. The merge parity corpus is the
  instrument for that, and it would have to cover the server's path too. Conflicts that need a person stay on the
  client either way.

### 3.6 Metamodel evolution on the server

Only the server sees every version of a metamodel and every change made under each. It could:

- **check an upload for compatibility** before accepting it: refuse one under which the current head no longer
  conforms, or require a migration with it;
- **record the schema version on every change package**, so a commit can be judged by the rules it was made under;
- **migrate on the server**, so a client too old to migrate, or one that is not EMF, still receives a current model.
  Today the workbench migrates on checkout; nothing else does. *(2026-12-16: since 2026-12-13 an operator can also
  run, on the server, a migration that an embedder registers; see [model-evolution.md](model-evolution.md) §6.)*

- **For it:** the offline-first case depends on it; it makes the desktop's schema fetch well defined; it turns a
  metamodel change from an operational surprise into a checked step.
- **Against it:** migration on the server means running migration logic there, with the same questions of isolation and
  limits as 3.3, and whatever describes a migration has the same growth risk as 3.2's rule vocabulary.

## 4. Considerations across all of them

- **Which copy is authoritative.** A client's local metamodel and the server's uploaded one can drift; the catalog's
  append-only namespace pointer already produced one such defect (`SharedNamespaceMetamodelDriftOverHttpTest`). Who
  may upload, how versions are named, and how a client confirms it holds the server's version matter more than how
  expressive the projection is.
- **Users offline across a metamodel change.** Edits recorded under version N arrive at a server on N+1. The server
  needs a stated policy: judge them under N, migrate them, or refuse with a path forward. Without the version on the
  change package it cannot tell which case it is in.
- **The trust boundary.** Each option either keeps the server authoritative for every writer, old clients and
  hand-written HTTP callers included, or depends on clients behaving. 3.1 and 3.2 under the refusing posture do the
  first at a cost that follows the commit.
- **One verdict for every client.** A rule only EMF can evaluate is a rule some writers cannot see in advance. The
  dry run is only honest if the client can run the same rule.
- **Projects with no metamodel.** Raw neutral and JSON-LD projects must keep working with no schema, and each option
  stays opt-in per project.
- **More than one metamodel per project.** A reference into a metamodel the schema does not carry is skipped today
  rather than guessed (`SchemaModelValidator`, the type check). Every new rule inherits that gap.
- **A fleet of servers.** Validators are cached per process and dropped on upload. Across nodes, a cache keyed by
  schema version, not by metamodel id, is what keeps two nodes from judging one commit differently.
- **The default posture.** Every rule added under the default records and accepts. Whether that default should move
  is `metamodel-aware-merging.md`'s decision 1, and it applies to every option here.

## 5. Recommendation

1. **Keep EMF at the edges**: upload, compatibility checks, migration and export, where its cost and risk are bounded.
   Keep the commit path on the projection (3.1), and grow it with a small declarative rule set (3.2) only when a
   concrete rule needs it.
2. **Do 3.6 first among the deeper options.** In order:
   - version the projection, and record the version on every change package;
   - judge a commit under the version it was made under, and say so in any refusal;
   - check an upload for compatibility against the current head before accepting it.
   Server-side migration can follow, once the compatibility check shows how often it would be needed.
3. **Revisit 3.5** once the client's merge has settled on the overlay, and only with the parity corpus extended to
   the server's merge.
4. **Avoid 3.3 and 3.4 on the commit path.** If a rule truly cannot be stated declaratively, run it at upload or
   under a separate, opt-in posture, never on every commit.

## 6. What this does not decide

- Whether the default posture should refuse (`metamodel-aware-merging.md`, decision 1).
- Whether containment cycles become a refusal (`metamodel-aware-merging.md`, decision 2).
- How a client presents a refusal, and what it offers the user next. That belongs with the desktop's schema fetch.

## 7. Decisions needed

1. **Is the neutral projection the only thing the commit path judges by?** This note says yes; 3.3 and 3.4 are the
   alternatives.
2. **Does a change package record the schema version it was made under?** This is `metamodel-aware-merging.md`'s
   decision 4, and 3.6 depends on it.
3. **What happens to a commit made under an older version:** judged under it, migrated, or refused?
4. **May an upload be refused** because the current head would not conform to it?
5. **Should the server ever merge** (3.5), or only accept and refuse?
