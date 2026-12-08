# ADR 0020 — An RCP integration kit: ship the display-thread discipline, not just the headless spine

- **Status:** **Accepted — tiers 1–3 built; tier 4 closed, mostly by declining it; the kit is published as a Maven jar as well as a p2 bundle.** `com.vellum.rcp.ui` ships the thread discipline
  (`BackgroundWork`, `ViewRefresh`, `DisplayUiExecutor`) and the sync-interaction UI (`MergeActions`, the merge
  wizard and its page, `CommitDialog`, the change tree behind a new `ChangeTreeSettings` seam) in both the SDK
  and application features, with five bundles as consumers — four from tier 1, and `com.vellum.workbench.app` once
  tier 3 gave it code to call (see *What building tier 3 found*). **Tier 2 was narrower than this record first
  described it**: `OpenedProject` and `SyncEngineService` depend on `RepositorySession` and three more session
  types, so they move with tier 3 — see *Plan*. **Tier 3 split into two destinations and handed a third to ADR
  0011**: `com.vellum.rcp.platform` takes the OSGi-but-not-UI bindings, the UI kit takes the plaintext guard, and
  the SWT-free session plumbing is 0011 phase 2's, which settles the overlap this record flagged as open.
  **Tier 4 delivered the kit README and declined the rest on evidence** — see *Plan*. **The guard's home is now
  settled: a test-scoped Maven artifact, `repository-buildscan`, and no bundle** — the engine plus one
  parameterised `DisplayThreadRule`, with this project's nine assertions staying behind and now driving the
  shipped surface. Three of the four options this record listed were refuted by measurement rather than
  preference; see *What closing the guard's home found*. The test harness takes the same answer. **The
  API-stability question is now decided and this record decides everything it raised**: no break in the three
  surfaces ships silently, because `published-api.txt` holds `javap -public` for every exported package and a
  guard recomputes it from the compiled output — and **`com.vellum.ui.host` is promised stable** on top of
  that, with its signatures in a hand-written `published-api-promise.txt`, its package exported at **1.0.0**
  while every unpromised package exports at 0.0.0 (since the 1.0.0 release; before it, at the 0.2.x bundle version), and a subset check that a re-baseline does not satisfy.
  `com.vellum.rcp.ui`, `repository-buildscan` and the four client tiers are visible and unpromised — visibility
  and stability turned out to be two questions, which is why one dump and one hand-written file do what three
  policies would not. **The scope this record argued for was then overruled**: the client tiers are pinned too,
  seven modules, and the guard was changed rather than enlarged — a failure classifies the
  difference and leads with removals, and the anti-vacuity floor is per module as well as global.
  **Plan step 6 is built**: the SWT-free display-thread helpers are `com.vellum.ui.host`, a module with no
  dependencies at all, with deprecated names left in `repository-clientkit` for the two of the three that were
  in `v0.2.2` — and the publication fact that decides which those are had to be re-verified, because the
  measurement that closed the step's shape read a grafted branch's first-commit date as a release date.
- **Date:** 2026-11-08
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0011](0011-headless-vellum-sdk.md) (the headless SDK this amends — it decides that the
  workbench *keeps* its UI, which is the sentence this record revisits),
  [ADR 0004](0004-offline-client-kit.md) (the SWT-free `repository-clientkit`, whose `UiExecutor` seam this
  builds on), [ADR 0010](0010-adding-eclipse-features-without-split-packages.md) (the packaging rule any new
  bundle obeys), [ADR 0003](0003-local-credential-store.md) (the credential store whose Equinox binding is one
  of the assets here);
  companion design notes [vellum-sdk.md](../design/vellum-sdk.md) and
  [the-workbench-sync-lock.md](../design/the-workbench-sync-lock.md) (what the thread discipline cost to get
  right).

---

## Context

ADR 0011 ships a headless SDK and says, twice and deliberately, that the UI stays where it is: *"the RCP
workbench retains all of its UI (views, dialogs, wizards, preferences, the reflective editor); only reusable
non-UI logic moves."* That was the right call for the problem it was solving — a headless integrator, a CLI, a
server-side embedder.

It leaves one audience unserved, and it is the audience most likely to adopt Vellum: **somebody building their
own Eclipse RCP application on top of it.** For them the SDK's entire UI surface is `com.vellum.emf.ui`, which
contains **one class** (`VellumUndoAction`). Everything else an RCP host needs sits in
`com.vellum.workbench.ui` — 112 Java files across 10 packages — which ships only in
`com.vellum.workbench.feature`, the *application* feature, not `com.vellum.sdk.feature`.

So an integrator today either depends on the whole workbench application bundle, inheriting 41 handlers, a
perspective, preferences pages and a reflective editor they did not ask for, or they reimplement the layer. In
practice they reimplement it.

**What they reimplement is the part that took this project longest to get right.** The display-thread
transport-call inventory ran to a dozen entries and is now four, every one a stated decision; retiring the rest
took a campaign spanning the share path, the history views, the auto-update reactions, the merge wizard's apply,
and finally Sync — which needed a design note, a benchmark, and a protocol change (optimistic commit instead of
a held lock) because moving the call was provably impossible. None of that is discoverable from the SDK. A
freeze is invisible until a user complains, and every one of these mistakes is available to make again.

Three further facts make the moment right rather than merely arguable:

- **ADR 0011's own keystone is already built.** `WorkbenchSession` is no longer a god-singleton: it is a static
  facade over an installable `WorkbenchContext` (`install` / `current` / `reset`), which is phase 2's
  "de-static" step. The hard dependency on global state that would have blocked extraction is gone.
- **The delivery path exists and is guarded.** `com.vellum.sdk.repository` publishes the SDK feature as a p2
  repository; `SdkP2RepositoryTest` asserts every SDK bundle is published and that the feature names nothing
  that does not exist; `SdkJarsAreBundlesTest` asserts each SDK module generates and ships a manifest *and* its
  sources. Adding a bundle to the SDK is a content change to a mechanism already proven.
- **The seam is already the right shape.** `UiExecutor` lived in `clientkit.host` when this was written,
  framework-neutral, and `DisplayUiExecutor` is its SWT binding — twenty lines in the workbench. The kit was
  built expecting this; the binding was simply never shipped. (The seam is now `com.vellum.ui.host`'s, by step
  6 below. Its shape never changed; only the package it is declared in, which turned out to be the thing
  stopping anybody reusing it.)

## Decision

**Add one bundle, `com.vellum.rcp.ui`, to `com.vellum.sdk.feature`, and make `com.vellum.workbench.ui` its
first consumer.** It carries the SWT/JFace-bound assets an RCP host needs and nothing else. ADR 0011's sentence
is amended to: *the workbench retains its application — views, handlers, perspective, preferences, the
reflective editor — and the reusable RCP layer beneath them moves.*

Four things are in scope, in the order they should land.

### 1. The display-thread discipline, and its guard

`BackgroundWork` — four entry points, each a different contract and each with a reason that was paid for:
`run` (a modal round), `reporting` (a progress-reporting round), `abandonable` (a round the user may stop, which
only some operations may honestly offer), and the void `run`. Plus `ViewRefresh` (the superseded-read cut) and
`DisplayUiExecutor`.

**And the guard, which is the part to lead with.** `DisplayThreadTransportCallsTest` derives every workbench
entry point from which a blocking transport call is reachable on the display thread, from one primitive
(`HttpClient.send`) and the compiled call graph, and asserts an acknowledgement file in both directions — a line
appearing is a freeze nobody meant to add, a line going is a fix. With it travel `detached-callbacks.txt`
(the declared cut points), `CallGraph`, `ClassFile`, and `CompiledOutput.requireFresh`, which refuses to grade
stale bytecode.

This is the only asset here that *finds* defects rather than preventing a known one, and it is the one an
integrator cannot write for themselves: it took this project several iterations to get the entry-point rule
right, including a stored-callback rule (rule 4) that retired an entry no reading of the code would have cleared.

### 2. The sync-interaction UI

`MergeActions` (both the forking read and the no-round-trip `describe`), `MergeWizard` and `MergeWizardPage`
over the kit's `MergeSession`, `CommitDialog` and the `changetree` package, `OpenedProject`, and
`SyncEngineService` with the `ProjectSyncStatus` badge decorator.

The view models are *already* kit-side and already shipped. It is the dialogs over them that every integrator
would otherwise rewrite, and the wizard in particular encodes decisions that are not obvious from the outside:
that the apply forks through the wizard's own container rather than `BackgroundWork` (a wizard already has a
progress area), that the conflict inbox read is a round trip wearing an accessor's name, and that a merge
resolved from a `PushConflictException` must *not* re-read it.

### 3. Session, connection and trust

`RepositoryConnector`, `RepositorySession`, `SavedServerRegistry`, `SavedServer`, and —  the part worth insisting
on — `EquinoxSecureCredentialStore`, `VellumTrustStore` and `PlaintextConnectionGuard`. ADR 0011 phase 2 already
claims the first two as non-UI; the security-relevant three are Equinox- and dialog-bound and therefore
currently out of scope for it.

An integrator who reimplements a credential store, a trust-decision prompt or a plaintext guard will get it
worse than this does, and the consequences are not cosmetic.

### 4. A handler preamble helper, and the test harness

Measured rather than asserted: of 41 handlers, **12** repeat the "Connect to a server first" guard, **11** the
selection guard, **3** the `isOnServer` guard, and **16** call `BackgroundWork`. That four-step preamble
(connect → selection → on-server → open) is a helper, not a framework, and the handlers themselves stay in the
application.

With it, the test assets: `WorkbenchBotTest`, `StubSyncGateway`, the model-provisioning fixtures, and the
stranded-shell teardown — without which an SWTBot case that fails with a modal dialog open reports correctly and
then hangs the build, because `osgi.noShutdown=false` cannot close a workbench with a modal child.

## Options considered

### A. Status quo — the SDK stays headless and RCP integrators copy the workbench

Cheapest, and what happens today. It is also how the display-thread inventory got to a dozen entries in the
first place: the mistakes are not exotic, they are what you get by calling a gateway method that looks like an
accessor. Every integrator rediscovers them, and unlike this project they have no guard to tell them.

### B. Depend on `com.vellum.workbench.ui` directly

Possible — the bundle already exports eight of its ten packages. But it drags in the whole application: 41
handlers, a perspective, preferences pages, the reflective editor, and a `plugin.xml` contributing menus the
host did not ask for. It also makes every workbench internal a de facto public API, including the
`dialogs` package that is currently `x-friends` to the test bundle alone.

### C. A new `com.vellum.rcp.ui` bundle in the SDK feature — **chosen**

One move, one bundle, obeying ADR 0010's split-package rule, with the workbench as its first consumer — which is
exactly the proof structure ADR 0011 used for the headless spine: if the application still works on top of the
extraction, the extraction lost nothing.

### D. Make the assets framework-neutral first, then bind to SWT

Attractive and wrong for this audience. `BackgroundWork` takes a `Shell` because a modal progress dialog *is*
the lock on concurrent editing — the share path depends on that, and the merge wizard's safety argument rests on
it. The framework-neutral seam already exists one layer down (`UiExecutor`); duplicating it higher up would buy
generality nobody asked for and lose the invariant.

## Consequences

- **`com.vellum.workbench.ui.dialogs` becomes a real export.** It is `x-friends:="com.vellum.workbench.tests"`
  today. Promoting it is a public-API commitment, not a manifest tweak, and it should be made knowingly.
- **This is a move, not an additive export.** ADR 0010's rule and `check-split-packages.py` (11 bundles today,
  `Fragment-Host`-aware) forbid two bundles sharing a package, so the classes relocate and every import in the
  workbench is rewritten. The lint is the check that it was done right.
- **The workbench's test bundle keeps working or the extraction is wrong.** 136 tests across the four rcp
  bundles are the regression suite for this change, and the display-thread inventory must stay at four
  throughout — if an entry appears, the move introduced a freeze.
- **The guard travels with an acknowledgement file that is specific to this project.**
  `display-thread-transport-calls.txt` names *our* four entries. An integrator's copy starts empty and fills
  with theirs, so the file ships as a template rather than as content — and that distinction needs stating in
  the bundle's README or the first adopter will delete our entries and wonder what broke.
- **Nothing in the wire protocol, the kit, or the headless SDK changes.** This is packaging plus relocation.

## Plan

Staged so that each step is independently useful and the first is the one with the highest return.

1. **The thread layer** — `BackgroundWork`, `ViewRefresh`, `DisplayUiExecutor`. The workbench becomes the first
   consumer. Done when the rcp tier is green and the inventory still reads four. **Built.**

   *This step originally read "the thread layer **and its guard**", listing the inventory guard, its support
   classes and the acknowledgement file. That contradicted this record's own "What this record does not decide",
   which says the guard's home is open between a test fragment, a separate `com.vellum.rcp.ui.guards` bundle and
   a documented recipe. A plan step cannot build a thing the same record says is undecided, so the guard stayed
   where it is and the step is corrected rather than the open question quietly closed.*
2. **The sync-interaction UI** — `MergeActions`, the wizard and its page, `CommitDialog`, the change tree.
   **Built.**

   *This step also listed `OpenedProject` and the badge decorator (`SyncEngineService`), and they could not go:
   `OpenedProject` imports `RepositorySession`, and `SyncEngineService` imports `RepositorySession`,
   `WorkbenchContext`, `SessionListener` and `WorkbenchSession` — all tier 3. Grouping them here was a guess made
   before anyone measured the coupling, and the measurement is one `grep` of each file's imports. They move with
   tier 3; the step is corrected rather than the overlap papered over.*
3. **Session, connection and trust.** **Built, as two moves and one hand-off**, which is what measuring the
   imports produced rather than what this step assumed:

   - `PlaintextConnectionGuard` → `com.vellum.rcp.ui`, behind a new `PlaintextPolicy` enum. It read
     `VellumPreferences` and its refusal dialog named "Vellum ▸ Preferences" — accurate in exactly one
     application.
   - `EquinoxSecureCredentialStore`, `VellumTrustStore` → a new **`com.vellum.rcp.platform`**. Neither touches
     SWT, JFace or `org.eclipse.ui`: they are OSGi bindings of client-kit seams. Putting them in the UI kit would
     force a headless OSGi consumer to pull SWT in to get a credential store — which is the complaint this record
     makes about the workbench, one layer down.
   - `RepositoryConnector`, `RepositorySession`, `SavedServer`, `SavedServerRegistry` → **not moved; ADR 0011
     phase 2's**. All four are SWT-free, which is that record's criterion, and a headless integrator should not
     reach an SWT bundle to get a session. **This settles the overlap** this record listed as undecided, by
     reading what each class imports rather than which list it appeared on.
   - `OpenedProject` and `SyncEngineService`, inherited from tier 2, are **still waiting**: they import
     `RepositorySession`, so they can only move once 0011 phase 2 has given it a home.
4. **The preamble helper and the test harness** — and a starter host. **Closed: one part built, two declined
   and one found to need nothing.**

   - **The kit README — built**, and it was already a commitment of this record rather than an extra: the
     *Consequences* section requires the acknowledgement file's template-not-content distinction to be stated
     "in the bundle's README". It also carries the one rule (never call a Vellum operation from the display
     thread), which of the three `BackgroundWork` shapes to pick and why `abandonable` is the one to think about,
     the `readConflicts`-vs-`describe` trap, and the guard's prefix-list lesson.
   - **The preamble helper — declined, with the measurement.** The repetition is real (12 handlers repeat the
     connect guard, 11 the selection guard) and it is not duplicated *logic*: each is a four-line guard with its
     own title and its own message, which is already as short as it can be. A helper would trade ~36 lines for a
     public API in a shipped bundle whose contract is "show a dialog when this is null", and would move each
     message further from its condition. Worse, the shared half is unavailable: the connect guard is built on
     `WorkbenchSession`/`RepositorySession`, so a helper in the kit would import them from the application and
     invert the dependency.
   - **The test harness — deferred to the guard's open question**, because it is the same question. Shipping
     `WorkbenchBotTest` and `StubSyncGateway` in the SDK feature would put SWTBot in the install of every
     adopter who wanted none of it. Whatever answer the guard gets — a test fragment, a separate bundle, or a
     recipe — the harness takes it too.
   - **A starter host — needed nothing built.** `com.vellum.workbench.minimal` already is one, at five classes,
     and it is driven by `com.vellum.workbench.minimal.tests`, so it is known to work rather than illustrative.
     The README points at it. A second example would have been a copy whose only distinction was being new.

5. **A bounded read, for a view something drives** — `OneReadAtATime` and an injected executor, the two things
   the section above names as present in the embedder's version and absent here. **Built, and not in this
   kit**, which is where the question *"how would this be tested?"* put it: every rule is about sequencing and
   none of them mentions a widget, so the state machine sits over `UiExecutor` and a `BooleanSupplier`, and
   `ViewRefresh.drivenInto` is the three lines that bind it to a `Control`. ADR 0004 had already decided that;
   the first attempt at a test located the decision, which is cheaper than an argument about layering. The
   ledger entry carries the rules, the defect the accessor reintroduced and the hand falsification. *It landed
   in `repository-clientkit` and step 6 then moved it to `com.vellum.ui.host`, so this step's original "in
   `repository-clientkit` rather than in this kit" is no longer where it is — the layering argument that put
   it outside the kit is unchanged and is what step 6 extended.*

   **The machine: four states over three fields, and a fifth box that is not a state at all.**

   ```mermaid
   stateDiagram-v2
     [*] --> Empty

     Empty --> Reading: wants(k)
     Empty --> Empty: wants(null) — no render, there is nothing to clear

     Reading --> Showing: answer lands, alive, k still wanted
     Reading --> Superseded: wants(another key) — remembered, not started (rule 2)
     Reading --> Reading: wants(the key being read) — no second read (rule 1)
     Reading --> Gone: answer lands, alive false (rule 3)

     Superseded --> Reading: answer lands — dropped, and the remembered key starts (rule 2)
     Superseded --> Superseded: wants(another key) — newest wins, the rest coalesce (rule 2)
     Superseded --> Empty: answer lands while the wanted key is null
     Superseded --> Gone: answer lands, alive false (rule 3)

     Showing --> Reading: wants(another key) — clear and render nothing first (rule 4)
     Showing --> Showing: wants(the key already showing) — no read at all (rule 1)
     Showing --> Empty: wants(null) — clear and render nothing (rule 4)
   ```

   The boxes are not fields. They are combinations of the three the object holds — `showing` (the key whose
   answer is on screen), `wanted` (the key most recently asked for) and `reading` (the key in the air):

   | box | the three fields |
   |---|---|
   | `Empty` | `showing == null`, `reading == null` — nothing on screen, nothing in the air |
   | `Reading` | `reading != null` and `reading == wanted` — nothing on screen, the right read running |
   | `Superseded` | `reading != null` and `reading != wanted` — the read running is for a key nobody wants now |
   | `Showing` | `showing == wanted`, `reading == null` — the answer is up and nothing is pending |
   | `Gone` | `alive` answered false |

   **Three things the picture is not, and each is a reason not to read it as the code.** *There is no state
   field*, which the table is really saying: `Reading` and `Superseded` differ only in whether `reading`
   equals `wanted`, so a reader who goes looking for an enum will not find one. *`Gone` is not a state the
   object enters*; it is `alive` answering false, asked twice — before scheduling and again when the answer
   lands — because both are reachable and the second is the one that matters. *And a failed read is not an
   error edge*: `read` throwing is caught and becomes the empty answer, so it takes the ordinary
   `Reading --> Showing` edge and leaves the view empty under the right key rather than full under the wrong
   one.

   **What the diagram is for** is the pair of edges that are easy to get wrong and invisible in prose:
   `Showing --> Reading` clears *before* the read starts, which is rule 4 and the rule the embedder's defect
   taught; and `Superseded` exists at all, which is rule 2 — a key arriving mid-read is remembered rather than
   started, so several arrivals cost one read and not one each. Superseding would have drawn
   `Reading --> Reading` there instead, and that difference is the whole of this class.

   **And one edge the diagram found uncovered, which is now covered.** `Superseded --> Empty`: a
   `wants(null)` arriving *while a read is in the air*, so the answer lands for a key nobody wants and the
   machine settles empty without rendering. The nine tests in `OneReadAtATimeTest` reached `wants(null)` only
   from `Showing`, after the worker had landed; the mid-read null was derived from the code and asserted
   nowhere. `aNullKeyArrivingMidReadDropsTheAnswerAndStartsNothing` is the tenth, and it is not the ninth with
   a line moved — an injection that weakens only the null half of the settle guard reds both null-key tests
   and leaves the coalescing test green, which is how we know the path is distinct rather than a restatement.

   *A picture of a machine is a different instrument from a list of its rules, and this is what the difference
   bought: each of the four rules was true and tested, and the question only the diagram asks — **which pairs
   of states are joined** — had an answer nobody had checked.*

   **The same injection also showed that `startIfNeeded`'s `wanted == null` branch cannot be reached.** The
   only way to get into it was to weaken the guard above it; in the code as it stands, `wants(null)` clears
   `showing` through rule 4 before that branch could see it, and the `equals(wanted, showing)` guard then
   returns on two nulls. It is harmless defensive code and it is **left alone** — the class came from a
   pull-based original where clearing the field was invisible until the caller next looked, so the branch may
   well have been live there, and deleting somebody's belt-and-braces on the strength of one afternoon's
   reachability argument is not a trade this record wants to make. Recorded so the next reader does not have
   to re-derive it.

   *Nothing in this tree drives it. The workbench's views are asked, not driven — which is why `ViewRefresh`
   was enough here, and why the embedder built this and we did not. It has a caller downstream; that is the
   point of shipping it and it is not the same as having one here.*
6. **An identity for the SWT-free half that is not the persistence SDK's.** **Built**, as
   `com.vellum.ui.host`. A packaging decision rather than a refactor, and listed as a step because the
   measurement that argues for it now exists.

   The embedder tried to adopt step 5 and could not. Their architecture rule — enforced in bytecode and again
   by a sweep of every `src/main/java` file — permits the name `com.humanfactor.emf.repository..` in exactly
   two of their packages, the ones that own persistence and migration. `OneReadAtATime` imports nothing of
   this SDK: it is a state machine over a `Function`, a `Consumer` and a `BooleanSupplier`. **Its package name
   is the whole obstacle**, and the rule it trips is one that every careful consumer of a persistence SDK has
   some version of. What they built instead is a test-scoped conformance check driving both state machines
   through one scenario table — which guards against drift and is not reuse, and which on its first run found
   a rule they had and this kit did not: rule 4, now in `OneReadAtATime`, because their defect is the one it
   is from.

   So: publish the SWT-free display-thread helpers under a coordinate whose packages say *UI plumbing* rather
   than *persistence SDK*.

   **Built.** `com.vellum.ui.host` is a module with no dependencies at all — the manifest bnd generates for it
   imports `java.lang`, `java.lang.invoke`, `java.util` and `java.util.function`, and nothing else, this
   project included — holding the three types, published in both features and wrapped in the target platform
   like every other SDK jar. What was open when this step was written was partly a measurement, and the
   measurement has been taken. One sentence of it was wrong:

   > *"`OneReadAtATime` imports nothing of this SDK: it is a state machine over a `Function`, a `Consumer` and
   > a `BooleanSupplier`."*

   It is also a state machine over a **`UiExecutor`**, which it takes as a constructor parameter and holds as a
   field. There is no `import` line for it only because the two share a package — so the absence of an import
   was read as the absence of coupling. **`OneReadAtATime` therefore could not move alone**, and the cheapest
   version of this step, the one the sentence implies, never existed. That also answered the third cost below
   rather than leaving it to be weighed: `UiExecutor` went, because nothing could be given away without it.

   - **What moved is three types, not a package.** `UiExecutor`, `DirectUiExecutor` and `OneReadAtATime`
     import nothing but `java.util.function` and `java.util.Objects`. The other three files in
     `clientkit.host` — `KeyValueStore`, `InMemoryKeyValueStore`, `Logger` — are host seams rather than
     display-thread helpers, nobody has asked for them, and they stayed. So the old package survives the move,
     which is what makes the deprecated names below natural rather than a leftover.
   - **It cost 9 files across 7 modules in-tree** — `repository-client` (a javadoc sentence),
     `repository-clientkit`, `repository-integration-tests`, `com.vellum.rcp.ui`,
     `com.vellum.workbench.tests`, `com.vellum.workbench.ui`, `vellum-sdk-emf-swt-editor` — plus every pom
     that names it, two `MANIFEST.MF`, both `feature.xml`, the target definition and `repository-rcp`'s
     freshness list. It is
     in a bundle `com.vellum.sdk.feature` publishes, so the external half is a real breaking change and not a
     rename, which is what the two deprecated names are for.
   - **"Unless the old names re-export" is not available in Java**, which has no type aliasing. What shipped is
     the nearest thing, and it is better than it sounds: a deprecated
     `interface UiExecutor extends <new>.UiExecutor {}` in the old package, plus a deprecated
     `DirectUiExecutor` that **forwards** to the moved class rather than re-implementing it — two inline
     statements would have been obviously correct today and would have been a second run-inline binding that
     nothing compares to the first. `UiExecutor` declares **two** abstract methods (`async`, `sync`), so it is
     not a functional interface and there is no lambda-compatibility question; an external class that
     `implements` the old name keeps compiling *and* stays assignable to the new type; and a caller passing the
     old type into a new API is fine. The break is one-directional and narrow: an external API whose **own
     parameter** is typed to the old name cannot be handed a new-typed instance. `OneReadAtATime` has no old
     name at all, because it was added after `v0.2.2`. Neither deprecation carries `forRemoval` — removal is a
     release decision nobody has taken, and a deprecation that promises one is a promise to an adopter this
     project has not made.

   **The publication fact had to be re-verified, and the first answer was wrong.** The measurement that closed
   this step's shape said `UiExecutor` was *first committed 2026-10-25* — after the last tag, which would have
   made the deprecated names unnecessary and this a clean rename. It was a graft artifact: this branch has **no
   merge base** with `v0.2.2`, and the commit `git log --diff-filter=A` named is a 3287-file graft. Asking the
   tag instead — `git cat-file -e v0.2.2:<path>` — finds `UiExecutor` and `DirectUiExecutor` present and
   `OneReadAtATime` absent, which is exactly the split the three types were given. **A `--diff-filter=A` date
   is relative to the branch you ask from**; on a grafted branch it is not a publication date, and it reads
   like one.

   **Doing nothing was an answer and it was not taken.** Its price was that the layer this record exists to
   share stayed unreachable from the one tier that had asked for it. What is still open is the part this step
   cannot close: the embedder's rule is theirs, nothing here proves their build accepts the new name, and
   nothing reproduces an adopter's *separate* build resolving the deprecated type out of the published jar —
   the in-tree compatibility test compiles both names in one unit, which is a weaker thing.

## What building tier 1 found

Two guards derived something from the old layout, and both broke in ways worth recording because neither was a
defect in the move.

**A scan derived "where the workbench code is" from "where `BackgroundWork` is declared."**
`TransportCallsLeaveTheDisplayThreadTest` walked `repository-rcp` for `BackgroundWork.java` and took its `src`
directory as the scope to search for unwrapped transport calls. Those were the same directory for as long as the
utility lived with its callers — so the derivation looked like a rule and was a coincidence. After the move it
walked a bundle of three classes with no transport calls at all, and its own `FEWEST_PLAUSIBLE_CALL_SITES` floor
caught it: *"a scan that matches nothing reports every call site as fine."* The scope is now derived from
`SESSION`, which already names the bundle whose record hands the client out — the callers are the subject, and
the wrapper is allowed to move.

**And the SDK feature test needed the new bundle named.** `SdkP2RepositoryTest.theFeatureNamesNothingThatDoesNotExist`
compares the feature's plugin list against the Maven *jar* modules, so an `eclipse-plugin` must be named in
`FROM_ELSEWHERE` with a reason — which is exactly what its failure message says, and what `com.vellum.emf.ui` has
been doing since it was extracted for the same reasons one layer down.

By contrast, two guards needed **nothing**: `check-split-packages.py` picked the bundle up by itself and now
reports 12 bundles where it reported 11, because its coverage is derived from the manifests rather than listed;
and the display-thread inventory stayed at four, which is the assertion that the move introduced no freeze.

## What building tier 2 found

**Moving code out of `com/vellum/workbench/` silently removed it from the freeze guard, and the acknowledgement
file caught it rather than a person.** `DisplayThreadTransportCallsTest` defined its scope as the single prefix
`com/vellum/workbench/`, used for the inventory's entry-point set and two reachable-from sets. That was the same
thing as "display-side code" right up until tier 1 moved `BackgroundWork` out of it — after which the class the
whole campaign was about was no longer watched, and a freeze introduced in it would not have appeared in the
inventory. Nobody noticed in tier 1. In tier 2 the declaration for `IWizardContainer#run` in
`detached-callbacks.txt` became *"about code that has gone"*, because its only caller
(`MergeWizard#performFinish`) had left the prefix — a file written about wizards reporting a coverage hole about
`BackgroundWork`, one layer removed. The scope is now two prefixes, and **widening it added no inventory
entries**, which is the separate good news that neither extraction introduced a freeze.

*Consequence for tiers 3 and 4: the guard's prefix list is not bookkeeping. Any further extraction either
appears in it or leaves the guard's coverage, and the thing most likely to notice is an unrelated declaration
going stale.*

**The change tree read six preferences, so it needed a seam.** `VellumPreferences` for name display, type icons,
the remembered filter and the auto-expand limit — fine for a widget living in one application, and the one thing
that stopped it being reusable. It now asks `ChangeTreeSettings`, the workbench binds that to its preferences
(`PreferredChangeTreeSettings`), and behaviour in the workbench is unchanged. All five workbench construction
sites had to be bound explicitly; leaving any of them on the defaults overload would have *silently* stopped
honouring a preference, which no test would have caught.

**And the label provider loaded its icons out of a hard-coded foreign bundle id.**
`AbstractUIPlugin.imageDescriptorFromPlugin("com.vellum.workbench.ui", path)` — so the reusable widget fetched
images from the application bundle by name, and dragged `org.eclipse.ui` in to do it. The eight `change_*.svg`
files moved with the widget (nothing else referenced them) and the loader now resolves against whichever bundle
the class was loaded from, which keeps this bundle free of `org.eclipse.ui`. That property is worth protecting:
an RCP host has that bundle anyway, but a kit requiring it cannot be used from an SWT/JFace application that is
not an Eclipse workbench.

Two smaller things: both moved dialogs imported a `handlers` class for a javadoc `{@link}` alone, and
`MergeWizard`'s own sentence said it was opened by `UpdateHandler` when `SyncHandler` has opened it since the
conflict path became interactive.

## What building tier 3 found

**Tier 3 was one bucket holding three destinations**, and the discriminator was already in the files: of seven
candidates, four import no SWT and no OSGi, two import OSGi and no UI, and one imports JFace. That is three
different homes, and the list had them as one. The measurement is one `grep` per file for
`^import org.eclipse.(swt|jface|ui)` against `^import org.eclipse.(equinox|core)`, which took less time than the
paragraph arguing about it would have.

**The prefix widened in tier 2 covered the new bundle with no change.** `DISPLAY_SIDE` was generalised to
`com/vellum/workbench/` plus `com/vellum/rcp/`, so `com.vellum.rcp.platform` is inside the freeze guard's scope
the moment it exists. Had tier 2 instead added the single literal `com/vellum/rcp/ui/`, this tier would have
re-opened the coverage hole that tier 2 closed — and nothing would have said so, because the stale declaration
that caught it the first time is now satisfied.

**And `com.vellum.workbench.app` was never wired to the kit.** Tier 1 added the import to four bundles and `app`
was not one of them, which only surfaced here because this is the first tier whose code `app` actually calls. A
reminder that "the consumers" is a set discovered by compiling, not by reasoning about which bundles look like
consumers.

## What building tier 4 found

**`repository-rcp/README.md` was stale before this ADR started, and the three tiers made it worse.** It opened
*"All nineteen are `tycho`-profile modules"* against a reactor of twenty-two — it had already missed
`com.vellum.workbench.app.tests`, which predates this record. Its layout block listed neither new bundle, its
SDK-feature line named the old contents, and *"the six `com.vellum.*` manifests"* had stopped being six some
bundles ago.

Both counts are now **derived rather than restated**: the README gives the command that answers each and says why
it carries no number. This is the fifth hand-maintained count to drift on this branch, after the 51 checks, the
`it/torture/` file count, the typed Windows line and the inventory header's own — and the first where the fix was
to delete the number instead of correcting it.

## The delivery half: a p2 bundle was only half an answer

This record's Context names the audience as *"somebody building their own Eclipse RCP application on top of
it"*, and tiers 1–3 put the assets in `com.vellum.sdk.feature`. That serves the half of that audience whose
build is Tycho. **`release.yml`'s deploy step is `mvn -B -ntp -DskipTests deploy` with no profile**, and the
Tycho world is behind one, so the kit reached the SDK's p2 repository and no Maven repository at all. An
integrator whose UI tier is a plain-Maven module — the ordinary shape, since SWT and JFace are on Maven
Central — could not depend on it, which is the reimplementation this record exists to stop, arriving by a
different road.

So `com.vellum.rcp.ui` is a plain-Maven `jar` module in the default reactor, with bnd giving it its OSGi
identity. **No new mechanism**: the four client tiers listed beside it in that feature —
`repository-core`, `-client`, `-clientkit`, `-clientkit-emf` — are already Maven jars with bnd-generated
manifests, wrapped into the target platform by a location whose `missingManifest="error"` asserts that they
*are* bundles rather than that bundles can be made of them. One more module uses it.

Nothing about what the kit ships changed. bnd's manifest keeps `Bundle-SymbolicName:
com.vellum.rcp.ui;singleton:=true`, `Bundle-ActivationPolicy: lazy` and a `Bundle-Version` derived from the
POM, so `feature.xml` and all five consumers are untouched — every one of them imports by package, not by
bundle. The platform dependencies are `provided`, because a library must not choose its consumer's SWT
fragment.

**What only the build could say**, recorded because each was invisible from reading:

- **`org.eclipse.core.runtime` has to be consumed by `Require-Bundle`.** bnd derived an Import-Package for it
  and target resolution then refused every consumer. That package is structurally split across platform
  bundles — the same condition `com.vellum.workbench.target.target` records for `org.eclipse.ui`, where it says
  a split *"cannot be curated away"*. The hand-written manifest did the right thing and never said why, so the
  obvious move was a trap with no sign on it. Only that one package needs it.
- **The freshness guard was not watching the kit.** It joined the wrapped-jar set without joining
  `require-fresh-vellum-jars`, so an edit would have left the Tycho tier testing the installed copy and
  reporting a pass — the fourth freshness guard, and the one this change could most easily have broken
  silently.
- **The execution environment was quietly weakened.** Compiled at the reactor's 17, the jar advertised
  `osgi.ee` 17: a weaker claim than the bundle has ever made, and one the pinned Eclipse 2025-09 platform does
  not support. The module pins 21, where the claim is actually made.

Three guards encoded assumptions this module is the first to break — `SdkJarsAreBundlesTest`'s parse of the
freshness list, `SdkP2RepositoryTest`'s two derivations, and the supertypes `SerialVersionUidPinnedTest` can
resolve. Each was taught the new shape without changing what it asserts; the ledger entry has the detail.

### The reimplementation this record predicted, found

This record's Context says an integrator *"either depends on the whole workbench application bundle… or they
reimplement the layer. In practice they reimplement it."* There is a known instance, and it is worth naming
here because it is evidence for the decision rather than a hypothetical: an embedder's RCP application carries
`OnePerTrack`, `ReadingTheLibrary` and `WhileSaying`, which are `ViewRefresh` and `BackgroundWork` arrived at
independently. Its own register holds the correspondence class by class.

**It also cost them the defect this kit's `ViewRefresh` documents.** Their three copies of the display-thread
hop check `Display.isDisposed()` while describing themselves as guarding a read that lands after a perspective
closed — the case only a widget check catches, which `ViewRefresh` rule 3 states and theirs did not. They found
it from a one-off CI failure. That is the argument for shipping this layer, made by the thing that happens when
it is not shipped.

**And two things their version has that this kit does not**, which is why adoption is not simply a deletion on
their side and is the agenda for the next tier:

- **Bounded concurrency.** `ViewRefresh` supersedes by generation and drops the stale answer, starting a Job
  per request. Theirs keeps at most one read in flight and coalesces everything arriving during it into a
  single follow-up — necessary because a 10 Hz beat drives it, where this kit's shape would start ten Jobs a
  second.
- **An injected executor.** `ViewRefresh` schedules its own `Job`, which a plain widget test cannot drive.
  Theirs takes the executor, and that is what makes their part tests deterministic.

**Both are now built — and adoption turned out not to be the deletion this paragraph assumed, for a reason
neither bullet saw.** Their architecture rule forbids their UI tier from naming `com.humanfactor.emf.repository`
at all, so what blocks reuse is the package the helper is published under and not anything it depends on. Plan
step 6 is that finding; step 5 is the two bullets above.

## What closing the guard's home found

The question stayed open for three tiers because it looked like a packaging preference. It was not: four
measurements decided it, and three of them refuted options this record had listed as plausible.

**The engine's inputs were already parameters, so publishing was a visibility change and not a design.**
`CallGraph.over(roots, ourNames, cutting, elsewhere, linkingStores)` is exactly the configuration an adopter
needs, because tier 2's prefix widening had already forced the display-side scope to stop being a literal. The
cost this record feared — "`CallGraph` and `ClassFile` acquire users outside this repository" — is real but
bounded: what became public is the surface four in-repo callers already used, minus two methods.

**No jar reading is needed, which was the objection nobody had written down and the one that would have killed
it.** The natural worry is that an adopter's Vellum dependency is a jar, so a graph from their handlers could
not reach a blocking call inside it. It does not have to: this project's own primitive is
`java/net/http/HttpClient#send`, a **JDK** class that is never among the scanned roots, so the graph already
terminates on a *reference* in scanned bytecode rather than on a body. An adopter names the Vellum operations
they must not call on the display thread and the engine works unchanged.

**The engine is not RCP-specific, which refutes the `com.vellum.rcp.ui.guards` name this record proposed.** It
has four callers here and three of them — `SerialVersionUidPinnedTest`, `SerializableScan`,
`SessionListenerCallbacksMarshalTest` — have nothing to do with the display thread. A bundle named for the RCP
kit would have misfiled a general build-scan library, and a bundle of any name would have landed in the install
of every adopter who wanted none of it, which is the objection this record raised in the first place.

**And a test-scoped Maven dependency makes that objection disappear**, which is only true since the kit became a
Maven jar. It is opt-in, reaches no runtime, and is invisible to `SdkJarsAreBundlesTest`, `SdkP2RepositoryTest`
and the target platform *by construction* rather than through an exception list — all three key off the bnd
plugin, and this module declares none. **So the test harness takes the same answer** this record said it would:
whatever SWTBot infrastructure ships, ships this way, and never into a p2 install.

**What is shipped and what deliberately is not.** `repository-buildscan` holds the engine and one rule,
`DisplayThreadRule`, which is the reusable half: config in, inventory and a two-way verdict out. The nine
assertions stay in `repository-integration-tests`, two of them naming this repository's own classes — and they
are now also the test of the shipped surface, since they drive it and the inventory still reads **four**. Two
smaller things fell out of the move: `CompiledOutput` asserted through JUnit, which a library handed to an
adopter's test classpath must not do, so it now returns the stale list and throws instead; and its failure
message named `repository-rcp/pom.xml`, which was this project giving adopters advice about a module they do not
have, so the remedy is a parameter.

## What this record does not decide

~~**Whether the kit is API-stable.**~~ **Decided: `com.vellum.ui.host` is, the other two are not, and no break
in any of them ships silently.** The question
was *"an SDK bundle invites dependents, and nothing here commits to keeping `BackgroundWork`'s four shapes or
`MergeActions`' two methods unchanged"* — and the ledger put the sharper half of it as *"no check would notice
a breaking change… which is honest and is not a mechanism."* Both halves are answered, and they are answered
differently:

- **One surface is promised stable and two are not.** `com.vellum.ui.host` **is** API-stable: its signatures
  are written down in `published-api-promise.txt`, the package is exported at **version 1.0.0**, while
  every unpromised package exports at 0.0.0 (since the 1.0.0 release; before it, at the 0.2.x bundle version), and a guard requires everything promised to still be published. It earns
  that where the others do not — it was carved out of the client kit's package *for* an external consumer who
  could not adopt it otherwise, it is three types and seven members over nothing but `java.util.function`, and
  its shape has not moved since `UiExecutor` was written in August. `com.vellum.rcp.ui`,
  `repository-buildscan` and the four client tiers are **pinned but not promised**: the kit grew three tiers in
  the month this was decided, the build-scan library's consumers are opt-in and can pin a version, and the
  client tiers are ADR 0011's to promise if it ever wants to.
- **A break is now an edit somebody made.** `published-api.txt` holds `javap -public` for every exported
  package of the three surfaces, and `ThePublishedApiMovesOnlyWhenSaidSoTest` recomputes it from
  `target/classes` and refuses any difference. A removed method, a renamed one, a narrowed parameter, a type
  that stopped being public: all of them are a diff a reviewer sees, with the guard's own message saying to
  put it in the commit message *"because an adopter reads that and not this file"*.

**Visibility and stability are two questions, and separating them is what let the three surfaces take one
mechanism and two answers.** This record expected them to diverge — *"the kit is application code an adopter
calls at runtime; the build-scan library is test infrastructure whose consumers are all opt-in and can pin a
version"* — and that distinction turned out to bear on **whether a break is allowed**, not on **whether it is
visible**. Visibility is the same answer for all three and it is one dump. Stability is a second file, and it
has to be a second file rather than a flag on the first: *re-baselining is the same gesture whether you added
a method or deleted one*, so a regenerated record cannot carry a promise. `published-api-promise.txt` is
written by hand, the guard requires it to be a **subset** of what is published, and the property was checked by
deleting a promised method, **re-baselining over the deletion**, and watching the promise still refuse.

**The scope argument this record made was overruled, and the guard was changed rather than merely enlarged.**
It said the client tiers should stay out: the three ADR 0020 surfaces are **39 class files**, while
`repository-core`, `-client`, `-clientkit` and `-clientkit-emf` are **798**, and *"a baseline that size is a
file whose diff gets waved through, which is worse than no baseline because it reads as a check."* They are
pinned now — seven modules, **837 class files, 701 public types, 4,624 members, 6,033 lines** — by decision.

The argument was not simply discarded; it named a real failure mode, so the two things it predicted would
break were fixed first. **A failure no longer puts two 6,000-line files side by side**: it classifies the
difference and leads with the *removals*, named and per module, reducing additions to a count, because an
addition cannot break a caller and a reviewer's attention is the scarce thing. **And the anti-vacuity floor is
now per module as well as global** — at 33 types a global floor meant *"the scan reached something"*; at 701 it
would let six of the seven modules come back empty and still clear it. Falsified by exporting a package a
bundle does not contain: the global floors passed and the per-module check named the module.

What is still out: `repository-server`, `repository-clientkit-samples`, and `com.vellum.emf.ui` /
`com.vellum.rcp.platform` — the last two because they are `eclipse-plugin`s, so pinning them would move this
guard behind the Tycho profile, where it would report a break only after the expensive build rather than
before it. The guard does not let any of that go unstated: every module that ships a source jar is either
pinned or carries a written reason, derived from the poms rather than listed, so a new published module cannot
arrive without one.

~~**Whether the guard belongs in a shipped bundle at all.**~~ **Decided: it belongs in a test-scoped Maven
artifact, `repository-buildscan`, and in no bundle.** The three options this record listed — a test fragment, a
`com.vellum.rcp.ui.guards` bundle, a documented recipe — were all written before the kit became a Maven jar, and
measuring the guard settled it against all three. See *What closing the guard's home found* below.

~~**Whether 0011's phase 2 and this ADR's step 3 are one piece of work.**~~ **Decided by building tier 3: the
four SWT-free session classes are ADR 0011 phase 2's, and the OSGi-but-not-UI bindings are
`com.vellum.rcp.platform`'s.** They overlapped on `RepositoryConnector` and `RepositorySession`, and the
overlap was settled by reading each class's imports rather than by arguing about which list it was on — see
the status line and *Plan* step 3. This item stood here as open for as long as the status line said it was
settled, which is the same drift this record keeps catching in counts, in a place nothing checks: a
*"does not decide"* section is a claim about the rest of the document.

*With that and the API-stability question above, this record decides everything it raised.*
