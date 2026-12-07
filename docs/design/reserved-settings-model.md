# Design note — The reserved settings model: a project's conflict settings, versioned with the project

**Status:** **partly built** — the core, the server, the client merge and the EMF edge are built; the Workbench
shows a project's settings and offers to share its own, and has no editor for individual rules (see
[As built](#as-built-2026-12-06)). · **Scope:** where a project's conflict-resolution settings live,
who may change them, how they merge, and who reads them: the project's blanket conflict policy, its feature joins,
and the per-feature order and key rules that today exist only where an EMF metamodel supplies them. · **Related:**
[reserved-structure-metamodel.md](reserved-structure-metamodel.md) (the precedent this follows),
[customizing-conflict-detection.md](customizing-conflict-detection.md) (`FeatureConflictPolicy`, the two venues),
[join-merge-policy-seam.md](join-merge-policy-seam.md) (`FeatureJoins`, `RegisterJoin`),
[the-conflict-inbox.md](the-conflict-inbox.md) (the three ways to answer),
[ADR 0002](../adr/0002-model-level-access-control.md) (model-level access control, proposed),
[ADR 0001](../adr/0001-repository-module-split.md) and [ADR 0014](../adr/0014-metamodel-neutral-model-content-type.md)
(why the core and server stay EMF-free). · **Grounded in** `clientkit/merge/{ConflictPolicy,ConflictPolicyStore,
ConflictPolicyManager,RegisterJoin}.java`, `conflict/FeatureConflictPolicy.java`, `merge/FeatureJoins.java`,
`integrity/KeyedUniquenessConstraint.java`, `launch/ServerLauncher.softConflictChecker`,
`client/workspace/directory/Structure.java`, `clientkit/emf/ResourcePerModelMapper.java`, and the Workbench's
`ConflictPolicyService`.

---

> **The settings that decide how a project's merges resolve belong to the project, not to whoever happens to be
> merging it.** Today they live in one Workbench installation's preferences, or nowhere. This note puts them in
> the project's own element graph, beside the structure model: shared by every client, versioned with the content
> they govern, editable offline, and readable by an EMF-free server.

## As built (2026-12-06)

The sections after this one are the design as written before anything was built, and the problem section describes
the code as it stood then. This section says what now exists, where it departs from the design and why, and what
each verification step showed. Every departure below was made because building the design as written would have
cost more or checked less; none changes what the design asks for.

**What exists.**

| Piece | Where | Note |
|---|---|---|
| Vocabulary, reader, invariants, edits | `repository-core`, package `model.settings` (`Settings`, `ProjectSettings`, `SettingsInvariants`, `SettingsEdits`) | In `model`, so the transpiled browser engine carries it with the `Merger` |
| The merge rules | `Merger`, `ConflictDetector.withFeaturePolicy`, `HeadlessMergePolicy.asksAPerson` | Every client gets them, the browser included |
| Commit-time invariants | `RepositoryService` commit path | Only for a commit that touches the settings |
| `ADMIN` for the settings | `SecuredRepositoryService.commit` | The whole commit is refused |
| The server's key check | `KeyedUniquenessConstraint.declaredBySettings`, installed by `ServerLauncher.softConflictChecker` | Gap 3 closed |
| Client reading and editing | `SettingsFacade`, `WorkspaceProject.settings()`, `SynchronizationController.committedSettings()`, `SyncGateway.projectSettings()` | |
| The blanket policy | `ConflictPolicyManager.effectivePolicy`, `PolicyMerge` | The committed policy beats the installation's |
| The EMF edge | `settings.ecore` and `EmfSettings` in the EMF client kit's main jar; `ResourcePerModelMapper`, `EmfModelMapper.domainOnly`, `StructuredEmfProject` | `project.settings` beside `project.structure` |
| The migration offer | `SharedConflictSettings`; the project properties dialog | Offered to an `ADMIN` only |

**Where it departs from the design.**

- **The vocabulary is in the core, not in `client/workspace/settings`.** The server needs it for its two checks and
  the browser's engine for the merge rules, and neither depends on the client. `client/workspace/settings` holds the
  client's facade instead.
- **The subtree is a namespace, not a parent hop.** Every settings element's id starts `settings:` (a rule's,
  `settings:rule:<uuid>`), so whether an operation touches the settings is answered from the operation alone. The
  server asks before it resolves any state, so a commit that does not touch the settings pays nothing for the check.
  The invariant check refuses a `FeatureRule` outside the namespace, so the two cannot drift apart.
- **The merge rules live in the `Merger`, not in each client.** The `Merger` already holds the workspace, the local
  edits and the exact incoming span, which is everything the incoming-head rule needs, so it computes the settings
  at the incoming head on each merge. It lays their order and key rules over its detector for that merge, and
  applies their joins ahead of the caller's policy. A decision touching the settings is settled by neither: a person
  answers it, or the merge aborts with the workspace untouched. "A person answers" is a mark a prompt carries
  (`InteractiveMergePolicy.askingAPerson`); the merge UI's prompt carries it and an automatic policy's does not.
- **`ConflictPolicyStore` is not replaced.** The installation's store stays as it is, and
  `ConflictPolicyManager.effectivePolicy` puts the project's committed policy in front of it, in the order "Who reads
  them" gives. That needed one new seam, `SyncGateway.projectSettings()`, and changed nothing for a project without
  settings.
- **The Workbench's place for it is the project properties dialog, not the Conflicts preference page.** The
  preference page is workspace-wide and has no project in hand. The dialog shows what the project sets, disables the
  installation's own choice when the project names a policy, and offers an `ADMIN` the migration. There is no
  editor for individual rules yet; `SettingsFacade` supports one, and no dialog uses it.
- **The root is created with its schema version in one create,** rather than a create and a set. The note's table
  shows two operations; one is the same change.

**Two consequences worth knowing.**

- A project's joins do not report a misfire to the Join Diagnostics view. The `Merger` applies them with no
  listener, because the view belongs to an installation and the joins now belong to the project.
- Rules are keyed by feature name, so a rule naming one of the settings model's own features (`rules`, say)
  governs detection on that feature too. A join cannot reach a settings decision; the only detection rules that
  could are an order relaxation, on a list whose order means nothing, and a key, which only raises.

**The verification plan, step by step.**

| Step | Result | Test |
|---|---|---|
| 1. The metamodel loads; every edit applies and reverses | Holds. The shipped `.ecore` matches the core vocabulary literal for literal, and settings survive EMF after each edit | `ProjectSettingsTest`, `ReservedSettingsSpikeTest` |
| 2. The commit-time check refuses each broken invariant | Holds, including a duplicate that only exists once a concurrent commit lands first | `ProjectSettingsCommitRulesTest` |
| 3. Rules for different features merge cleanly | Holds | `MergerHonoursProjectSettingsTest` |
| 4. A settings conflict is answered by a person even under `KEEP_MINE`; headless, the sync aborts | Holds, at the `Merger`, at the Workbench's resolution seam, and in a real browser, where revert is the only way out | `MergerHonoursProjectSettingsTest`, `ProjectSettingsAcrossClientsTest`, `run-project-settings.mjs` |
| 5. A local, unpushed change does not decide its own sync | Holds, for detection rules and for the blanket policy | both of the above |
| 6. A `WRITE`-only commit touching the settings is refused whole | Holds, including an edit of a rule's id from outside the settings' own features | `ProjectSettingsCommitRulesTest` |
| 7. The server flags a duplicate key across two commits, and only with the rule | Holds, both halves, through the launcher's own checker | `TheServerChecksModelIntegrityTest` |
| 8. A project with no settings behaves exactly as today | The existing suites ran unchanged | the module suites |
| 9. What an older EMF client does with a project that has settings | **Its editor, export and history view refuse to map the project, naming `ProjectSettings`; it does not drop or corrupt the settings.** Its sync is unaffected, because the operation layer is metamodel-agnostic | `ReservedSettingsSpikeTest` |

So the compatibility story is: an older client can still sync a project that has adopted settings, and cannot open
its models in an EMF editor until it is updated. An older *server* accepts a settings change from any writer and
does not check the invariants. Adopting settings is therefore a decision to update the server first and the clients
before anyone opens the project in an editor.

**In a browser (2026-12-07).** `vellum-client-web/e2e/run-project-settings.mjs` runs the transpiled engine in
Chromium against the live server, on projects that carry settings, and holds to 18 checks. The committed join, key
and policy are in force over the browser's own policy and over its unpushed settings edits, and the server refuses a
writer's settings push whole and an admin's contradictory rule. It also established what a browser user can do about
a conflict on the settings: **nothing but revert.** A browser answers conflicts with one named rule for the whole
merge (`PreferLocal`, `PreferIncoming`, `AbortOnHardConflict`), never as a person, so `update`, `resolve` and
`commitWithRebase` all abort on one, the inbox shows it, and the workspace is left exactly as it was. `revert` is the
way out, and it discards every pending edit, not only the settings one. That is the design's rule holding, and it
is also a usability gap: a browser has no way to say "a person chose this", which a desktop merge UI's prompt can.
The fix would be a browser resolve that a UI marks as answered by a person, the counterpart of
`InteractiveMergePolicy.askingAPerson`; it is not built, because what such a mark may claim is a decision for the
project, not a test.

**The Workbench dialog is driven.** `TheProjectPropertiesDialogShowsTheProjectsSettingsTest` opens it in the real
product and drives it with SWTBot: the share, its confirmation and what it records, a cancelled confirmation, a
writer's read-only view, and no working copy.

**What is still open.** The browser's person-answered resolve, above. The three questions at the end of this note. On the third, the overlay reaches a
reservation-backed detector and raises the same key conflict there; that is not the bit-identity the question asks
about, and it is not asserted.

## The problem, as the code stands

Three gaps, each checked in the code rather than assumed.

**1. The blanket conflict policy belongs to a Workbench installation.** `ConflictPolicyService` binds the kit's
`ConflictPolicyManager` to Eclipse **instance-scoped preferences** (node `com.vellum.workbench.ui/conflict`): a
per-project override, plus a workspace default under a reserved key. The four values are `ASK` (the default),
`KEEP_MINE`, `KEEP_THEIRS` and `LAST_WRITE_WINS`. So:
- two people set different policies for the same project and resolve the same conflict differently;
- a teammate who checks the project out inherits nothing, and gets `ASK` or their own workspace default;
- a browser or headless client cannot see the setting at all.

**2. Feature joins are not even per project.** The join declarations (`MAX`, `MIN`, `OR`, `AND`; ADR 0009 Tier A)
are stored under `com.vellum.workbench.ui/conflict.joins`, keyed by **feature name alone**. Every project in one
Workbench shares them, and every other Workbench has its own.

**3. The per-feature order and key rules exist only where an EMF metamodel is present.** A `FeatureConflictPolicy`
comes from `EmfModelMapper.conflictPolicy(ePackage)`, or from code. The browser client, the EMF-free families
(Rubric, JSON-LD) and the **server** have no metamodel to derive one from. The consequence on the server is
concrete:
- `ServerLauncher.softConflictChecker` installs four integrity constraints: sibling uniqueness, referential
  integrity, single container and acyclic containment.
- It does **not** install `KeyedUniquenessConstraint`, because that needs a policy and the server has none
  (`ContainmentInvariantsTest` records why).
- So the "server net" that [customizing-conflict-detection.md](customizing-conflict-detection.md) describes exists
  in code and does not run in a standard deployment. A duplicate key introduced across two separate commits is
  caught nowhere.

## Approach in one line

Model the settings as **ordinary elements in the project's own element graph**, under a second well-known root,
exactly as the structure model does for names and folders. Every change to them is then an ordinary operation:
versioned, diffable, reversible, recordable offline and conflict-detected, with no new machinery. The EMF-free core
reads them by feature name, and an `.ecore` describes them to EMF tools.

## The settings metamodel

`settings.ecore`, nsURI `http://www.humanfactor.com/ProjectSettings/1.0.0`, loaded beside the domain metamodels the
way `structure.ecore` is.

```mermaid
classDiagram
    class ProjectSettings {
        <<singleton root>>
        +String schemaVersion
        +ConflictPolicyKind conflictPolicy [0..1]
    }
    class FeatureRule {
        +String feature
        +OrderRule order [0..1]
        +String key [0..1]
        +JoinKind join [0..1]
    }
    class ConflictPolicyKind {
        <<enumeration>>
        ASK
        KEEP_MINE
        KEEP_THEIRS
        LAST_WRITE_WINS
    }
    class OrderRule {
        <<enumeration>>
        SIGNIFICANT
        IGNORE
    }
    class JoinKind {
        <<enumeration>>
        MAX
        MIN
        OR
        AND
    }
    ProjectSettings "1" o-- "*" FeatureRule : rules (containment)
```

Sketch:

```
EPackage settings  nsURI "http://www.humanfactor.com/ProjectSettings/1.0.0"

  EClass ProjectSettings                       // the one settings root, id "settings:root"
    schemaVersion  : EString
    conflictPolicy : ConflictPolicyKind [0..1] // unset: the client's own default applies, as today
    rules          : FeatureRule [0..*]  containment

  EClass FeatureRule
    feature : EString                          // the feature NAME an operation carries; unique among rules
    order   : OrderRule [0..1]                 // IGNORE relaxes soft index conflicts to none
    key     : EString [0..1]                   // the attribute that must be unique among the feature's elements
    join    : JoinKind [0..1]                  // resolve a value conflict on this feature by a join

  EEnum ConflictPolicyKind { ASK, KEEP_MINE, KEEP_THEIRS, LAST_WRITE_WINS }   // = clientkit ConflictPolicy
  EEnum OrderRule          { SIGNIFICANT, IGNORE }                            // = the EAnnotation's order=
  EEnum JoinKind           { MAX, MIN, OR, AND }                              // = clientkit RegisterJoin
```

**Why keyed by feature name.** Operations carry only a feature name, which is why `FeatureConflictPolicy` and
`FeatureJoins` are both name-keyed. A rule keyed by anything richer would have to be flattened back to a name
before the strategy could use it. The homonym rule `EmfModelMapper` already applies carries over: a name is
unordered only if every feature of that name is, and a key is used only if all keyed homonyms agree.

**Why one element per feature, not three maps.** Each `FeatureRule` attribute is its own conflict unit,
`(ruleId, "join")` for example. Two admins changing rules for *different* features never conflict, and two changing
*different aspects* of one feature's rule never conflict either. A map serialized into one attribute would make
every edit collide with every other.

**Why the enums mirror the kit.** `ConflictPolicyKind` and `JoinKind` are the existing `ConflictPolicy` and
`RegisterJoin` values one for one, so reading the model is a lookup, not a translation. A value added to either
enum is a `schemaVersion` change here.

## Identity & invariants

- **The root is well-known.** `ModelElementId.fromString("settings:root")`, beside `Structure.STRUCTURE_ROOT`
  (`structure:root`), and in the same EMF-free style: a `Settings` constants class in
  `client/workspace/settings`, feature names as strings.
- **It is not part of the structure tree.** The settings root is a second top-level root, not a `Model` under
  `ProjectStructure`. It is not user content, so a directory listing should not show it. Every layer that
  enumerates a project's roots must therefore treat `settings:root` as reserved, as it already treats
  `structure:root`.
- **Absence is the default.** A project with no settings root behaves exactly as today. The root is created
  lazily, by the first edit, as one composite operation.
- **Invariants, refused at commit.** This needs a check that does not exist yet.
  [reserved-structure-metamodel.md](reserved-structure-metamodel.md) specifies the same for sibling names, but in
  production `CommitValidator` checks element ids, not names, and sibling uniqueness runs only as the server's
  asynchronous soft warning (`ServerLauncher.softConflictChecker`). A warning is not enough here: a contradictory
  rule would change how merges resolve before anyone read it. So the settings get a commit-time check of their own,
  beside `CommitValidator`, refusing a commit that breaks any of these:
  1. `FeatureRule.feature` is non-empty and unique among the rules.
  2. A rule sets **either** `join` **or** `order`/`key`, never both. A join resolves a *value* conflict on a
     single-valued feature; order and key govern a *many-valued* reference. A rule with both is a contradiction,
     refused at commit rather than resolved by guessing.
  3. `key` is a syntactically valid feature name. Whether it names a real attribute is checked where a metamodel
     exists (an EMF client) and cannot be checked where none does (the server).
  4. At most one `ProjectSettings` element, and only at `settings:root`.

## How it rides the algebra

| Intent | Operation(s) | Conflict unit |
|---|---|---|
| Set the blanket policy | `AttributeOperation(settings:root, "conflictPolicy", old, new)` | `(settings:root, "conflictPolicy")` |
| Add a rule | `CompositeOperation([create FeatureRule, set feature, set join/order/key, add to rules])` | the new rule's attributes, and `rules` |
| Change a rule's join | `AttributeOperation(ruleId, "join", old, new)` | `(ruleId, "join")` |
| Remove a rule | `CompositeOperation([remove from rules, delete])` | `rules`, and every attribute of the rule |
| Create the root | `CompositeOperation([create ProjectSettings, set schemaVersion])` | — |

Two admins adding a rule for the *same* feature concurrently both pass the merge: different elements, so no
operation conflict. The first commit then wins, and the commit-time check above refuses the second by invariant 1:
refuse at commit, fix and retry.

## The merge rule for the settings themselves

**A project's settings never decide how a merge of the settings resolves.** Two rules follow.

- **Hard conflicts under `settings:root` are always `ASK`.** Whatever `conflictPolicy` says, and whatever blanket
  policy a client passes, a decision with any operation under the settings root is answered interactively, or the
  sync aborts with the workspace untouched. `KEEP_MINE` on a settings conflict would let whoever syncs last
  silently overwrite a colleague's policy, which is the divergence this note exists to end. Headless and browser
  clients cannot ask: a settings conflict aborts their automatic sync and surfaces as an inbox, as the conflict
  inbox already does for a policy that declines.
- **A merge uses the settings committed at the incoming head, never local pending edits.** A local, unpushed change
  to the policy cannot loosen how its own sync resolves. Settings take effect when committed: one rule, the same
  for every client, and checkable.

Bootstrapping follows from both. The settings model's own merge uses fixed defaults: `ASK`, and
`FeatureConflictPolicy.defaults()`. Reading the settings never requires the settings.

## Who may change them

**Project `ADMIN` only.** Authorization is project-scoped today: [ADR 0002](../adr/0002-model-level-access-control.md),
which would make writes model-scoped, is still *Proposed* and its resolver is not built. Any `WRITE` holder could
therefore commit a settings change. Waiting for ADR 0002 is unnecessary, because the subtree is well-known:

- **On commit, the server checks every operation, and its sub-operations, against the settings subtree.** An
  operation targets the settings subtree when its element is `settings:root` or a `FeatureRule` under it. The
  `rules` containment is the only path, so the check is one parent hop.
- **A commit touching the settings needs `ADMIN`, or the whole commit is refused.** All-or-nothing, as ADR 0002's
  Phase B specifies, so the atomic commit and its idempotency token keep their meaning.
- **This is ADR 0002's Phase A resolver specialised to one subtree.** When 0002 lands, it becomes one instance of
  it: the settings subtree with an `ADMIN` grant.

Clients mirror it for usability, not for security. The Workbench's **Vellum ▸ Conflicts** preference page edits
the project's settings when the user is an `ADMIN`, and shows them read-only otherwise.

## Who reads them, and how cheaply

- **Clients.** `ConflictPolicyStore` is already the persistence seam behind `ConflictPolicyManager`. A store backed
  by the settings model replaces the preference store for projects that have settings. The effective policy for a
  project is resolved in this order:
  1. the committed `conflictPolicy`;
  2. the client's local default, kept for projects with no settings;
  3. `ASK`.
- **Joins and feature rules are built from the `FeatureRule`s,** EMF-free, so the browser, the headless SDK and the
  EMF-free families get them too. On an EMF client, rules **override** the metamodel-derived policy feature by
  feature: an explicit project rule beats a derivation, as the `EAnnotation` already does.
- **The server builds a `KeyedUniquenessConstraint` per project from the keyed rules** at the head being checked,
  and adds it to the soft-conflict checker. That closes gap 3: the second venue finally runs, and only where a
  project has declared a key, so a project without settings gets no check that checks nothing.
- **Never replayed on the hot path.** Rules are read from materialized head state, which the snapshot cache already
  serves. They are a handful of elements per project.

## Migration

- **Nothing moves automatically.** Today's settings are per installation and may differ between users. An
  automatic import would make whoever opens the project first decide for everyone, silently.
- **The Workbench offers, and an `ADMIN` accepts.** When an `ADMIN` opens a project with no settings, or with
  settings that differ from their local ones, the Workbench offers *"Share these conflict settings with the
  project"*. It shows the policy and the joins it would commit, and commits them as one change.
- **Joins migrate as rules.** Workspace-wide joins become per-project `FeatureRule`s, and only on request.
- **Local preferences remain the fallback** for projects with no settings, so a user who never shares sees no
  change.

## What it changes at the EMF edge

- **`settings.ecore` ships in a main jar,** the EMF client kit's, so an EMF client can map a project that contains
  settings. Today `structure.ecore` exists only in test resources, and `ResourcePerModelMapper` assumes the caller
  registers the structure package. The settings package should not repeat that assumption silently.
- **Per-model serialization gains one resource,** `project.settings`, beside `project.structure`.
- **Open: what an older EMF client does** when a project contains a root whose package it has not registered. The
  spike below answers this before anything ships.

## What this does not cover

- **Access control lists.** They stay in the server's database. Authorization must be server-authoritative and
  synchronous, and a model edited offline and merged is neither. The settings subtree's own `ADMIN` check is the
  one exception, and it is enforced by the server.
- **Other project settings,** such as the per-project snapshot interval, which has its own table. They are
  candidates for later `FeatureRule`-like additions, once this model has shipped and been lived with.
- **Server-wide defaults.** Nothing here changes a client's local default or adds a fleet-wide one.

## Verification, before anything ships

A spike in the shape of `StructureManipulationSpikeTest`, then the guards. Each needs a falsification that breaks
it.

1. `settings.ecore` loads, and every operation in the table above applies and reverses.
2. The commit-time check refuses each broken invariant: a duplicate rule, a rule with both a join and an order or
   key, a second `ProjectSettings`.
3. Two clients edit rules for different features offline: the merge is clean.
4. Two clients change the same rule's join: hard conflict, answered `ASK` even with a `KEEP_MINE` blanket policy.
   Headless, the sync aborts with the workspace untouched.
5. A local, unpushed policy change does not alter how its own sync resolves.
6. A `WRITE`-but-not-`ADMIN` commit touching the settings subtree is refused whole; the same commit from an `ADMIN`
   lands.
7. A project with a keyed rule: the server's soft-conflict sweep flags a duplicate key committed across two separate
   commits. Without the rule, nothing is flagged. Both halves are asserted.
8. A project with no settings behaves exactly as today. The existing conflict and merge suites run unchanged.
9. An EMF client that has not registered the settings package opens a project that has settings. Record what
   happens; it decides the compatibility story.

## Open questions

- **Settings on branches.** The settings live in the project graph, so a branch carries its own copy. That is
  probably right, since a branch can trial a policy, but merging a branch then merges its settings, and rule 1 above
  makes every such conflict interactive. Is that acceptable for a long-lived branch?
- **History, not just state.** The history browser would show who changed a policy and when for free. Should the
  merge audit trail (`InMemoryMergeAuditLog`) record *which settings version* resolved each merge?
- **The other conflict engine.** The sync path builds its detector with `ConflictDetector.reservationBacked`, and
  `ReservationConflictDetector` takes a `FeatureConflictPolicy`, so it can honour the same rules. The
  reservation-conflict note says it is bit-identical to the pairwise strategy; the spike should assert that for
  rules from the settings model rather than inherit it.
