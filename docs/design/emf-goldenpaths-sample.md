# EMF Golden Paths — a type-safe Extended Library sample over the Workspace SDK

**Status:** **built.** Shipped as [`vellum-sdk-emf-goldenpaths-sample`](../../vellum-sdk-emf-goldenpaths-sample/) (a
narrated, fully asserted **29-scene** `ExtendedLibraryGoldenPathsTour` guarded by `ExtendedLibraryGoldenPathsTourTest`) over
the type-safe [`vellum-sdk-emf-sample-model`](../../vellum-sdk-emf-sample-model/). This note keeps its original options
analysis below; the **[Realized](#realized--what-was-built)** section records what was actually built and how the choices
resolved. It drives Vellum's offline collaboration loop through the **built Golden Paths** convenience layer —
`EmfWorkspace` / `EmfWorkspaceProject`, `LocalServer`, `RemoteChangeWatch`, `orThrow` — rather than the low-level spine,
and edits with the **type-safe generated classes** of the classic Extended Library metamodel so the code reads the way an
EMF developer thinks (`book.setAuthor(writer)`, `book.setCategory(BookCategory.SCIENCE_FICTION_LITERAL)`), not through
reflection.

**Related:** [vellum-sdk-golden-paths.md](vellum-sdk-golden-paths.md) (the six-option convenience layer this sample
exercises — all built), [emf-extlibrary-sample-app.md](emf-extlibrary-sample-app.md) (the *first* EMF sample, which
drives the raw spine reflectively — the companion this one pairs with), [vellum-sdk-cookbook.md](vellum-sdk-cookbook.md)
(the drift-guarded recipe discipline this note's literate form reuses), [vellum-sdk.md](vellum-sdk.md) (the SDK façade),
[ADR 0008](../adr/) (the metamodel-mapping contract).

---

## Realized — what was built

The sample shipped as two plain-Maven, JDK-only modules, and the load-bearing prediction held exactly: **not one line of
Vellum changed to edit type-safely.** Registering the generated package was the whole requirement — the mapper's
`EcoreUtil.create` handed back real `BookImpl`/`LibraryImpl` instances that cast straight to `Book`/`Library`.

- **[`vellum-sdk-emf-sample-model`](../../vellum-sdk-emf-sample-model/)** — the type-safe Extended Library model. Now
  built as **Option A1 (generate from the `.genmodel`)**: the 35 `org.eclipse.emf.examples.extlibrary` Model sources are
  regenerated in a plain-Maven, JDK-only build by [ModelForge](https://github.com/sdybiec/ModelForge)
  (`modelforge:generate`, `projectTypes=MODEL`; the plugin was Cambium's `emf-codegen-maven-plugin` until it moved) directly from `extlibrary.ecore`/`.genmodel` under `resources/model` —
  no Eclipse / Tycho / p2 runtime. `extlibrary.genmodel` is the single source of truth; the generated Java stays
  source-controlled and is regenerated **in place** over `src/main/java` so JMerge preserves the classic example's one
  `@generated NOT` hand edit — `Writer.getName`/`setName`, which split the derived, transient, volatile `name` into
  `firstName`/`lastName` (the same derived-`name` fact scene 29 leans on). Regeneration is idempotent and opt-in
  (`mvn -Pemf-regen generate-sources`), so ordinary `mvn install` compiles the committed sources and never rewrites a
  tracked file. A 3-test `ExtendedLibraryModelSmokeTest` pins package self-registration, the `Book.author`↔`Writer.books`
  `eOpposite`, and the unsettable enum — and the `Writer.setName` split, which a pure regeneration into a clean output
  dir would have reverted to a throwing stub, is exactly what proves JMerge is doing its job. The Tycho/OSGi bundle
  `repository-rcp/org.eclipse.emf.examples.library` remains the RCP-side copy; this is its EMF-only sibling. A1 supersedes
  the earlier A2 (vendoring) now that the codegen mojo runs without an Eclipse runtime — this validates the generator path
  that Edit/Editor generation will build on.
- **[`vellum-sdk-emf-sample-edit`](../../vellum-sdk-emf-sample-edit/)** — the generated **EDIT tier**
  (`org.eclipse.emf.examples.extlibrary.provider`: the `ItemProviderAdapterFactory` + one `ItemProvider` per class that
  give EMF.Edit its labels, icons, child descriptors and property sources). Generated from the *same* `extlibrary.genmodel`
  (`projectTypes=EDIT`), it follows the **same in-place, checked-in, JMerge-preserving** workflow as the Model tier: the
  generated Java is source-controlled under `src/main/java` and regenerated in place, opt-in, via
  `mvn -Pemf-regen generate-sources`, so `@generated NOT` hand edits survive. It carries one —
  `WriterItemProvider.getText`, which renders a writer as `"<name> (Writer)"` instead of the stock `"Writer <name>"`, the
  EDIT-tier counterpart to the Model tier's `@generated NOT` `Writer.getName` split — pinned by the smoke test so a regen
  that dropped it fails the build. The generated `plugin.properties` + `icons/` are committed under `src/main/resources`
  and ship at the jar root (the standalone `EMFPlugin` resource locator resolves them there), so
  `getText`/`getImage`/property display-names work outside OSGi — pinned by a 4-test `ExtendedLibraryEditSmokeTest`. Two
  wrinkles the Model tier doesn't have, both handled in the `emf-regen` profile: the EDIT generator flattens its non-Java
  output (`plugin.properties`, `icons/`, and the OSGi descriptors `plugin.xml` / `MANIFEST.MF` / `build.properties`) into
  the source dir, so a `maven-clean` step strips those stray copies back out of `src/main/java` after each regen, leaving
  it pure Java (the committed `src/main/resources` copies stay authoritative). One honest edge: the generated
  `EXTLibraryEditPlugin` nests an
  `Implementation extends EclipsePlugin`, whose supertype chain reaches `org.eclipse.core.runtime.Plugin`, so that one
  class needs `org.eclipse.core.runtime` at **`provided`** scope to compile. It is dead code standalone (only the OSGi
  framework instantiates it; no `Platform` runs here), not shipped, and not transitive — the single OSGi seam the
  Editor/RCP integration will build on. The Tycho/OSGi bundle `repository-rcp/org.eclipse.emf.examples.library.edit`
  remains the RCP-side copy.
- **[`vellum-sdk-emf-sample-editor`](../../vellum-sdk-emf-sample-editor/)** — the generated **EDITOR tier**
  (`org.eclipse.emf.examples.extlibrary.presentation`: `EXTLibraryEditor`, `EXTLibraryActionBarContributor`,
  `EXTLibraryModelWizard`, `EXTLibraryEditorPlugin`), from the *same* `.genmodel` (`projectTypes=EDITOR`). This closes
  the three-tier proof — Model, Edit, **and Editor** all generate from one genmodel in a plain-Maven, JDK-only build. It
  is deliberately **generate-only**: the Editor tier extends the Eclipse UI/workbench stack (`MultiPageEditorPart`, JFace
  `TreeViewer`, SWT, `org.eclipse.emf.edit.ui`, `org.eclipse.ui.ide`) and can only be **compiled and run inside an
  Eclipse/OSGi runtime** — the job of the Tycho bundle `repository-rcp/org.eclipse.emf.examples.library.editor`, and the
  deeper RCP integration this whole proof unblocks. So the generated sources are not added as a compile root
  (`addCompileSourceRoot=false`) and nothing is compiled here; a 4-test `ExtendedLibraryEditorGenerationTest` reads the
  generated source text — asserting the full `presentation` package, the `@generated` markers, the editor runtime
  resources (`plugin.properties` + wizard icons), and that the generated type set **matches the RCP bundle's** editor
  sources (a generation-fidelity check against its compile+run home). Like the EDIT tier it carries no `@generated NOT`,
  so it regenerates cleanly on every build.
- **[`vellum-sdk-emf-goldenpaths-sample`](../../vellum-sdk-emf-goldenpaths-sample/)** — the narrated
  `ExtendedLibraryGoldenPathsTour` (**Option B1**), with its README as the literate companion (a lighter B4). Every
  scene asserts inline via `require(...)`, so `ExtendedLibraryGoldenPathsTourTest` is a regression test over the whole
  tour, and the seed is authored type-safely (`EXTLibraryFactory` → `mapper.toProject`) end to end.

**Twenty-nine asserted scenes**, driving the core loop through the handles and dropping to the layer each remaining
operation lives at, naming it: (1) provision & share, (2) checkout, (3) offline divergence, (4) commit-with-rebase
convergence, (5) conflict detect/resolve, (6) live auto-update over SSE (`RemoteChangeWatch`), (7) do/undo,
(8) attachments, (9) history & revert, (10) presence over a WebSocket, (11) the rich-metamodel breadth,
(12) permissions, (13) branch & merge, (14) interactive conflict inbox, (15) declarative conflict policy,
(16) validation before commit, (17) file conflict, (18) version diff & diagnostics, (19) realtime admission control,
(20) pessimistic-locking sync, (21) sync under a merge policy, (22) repository admin, (23) local-server
adopt/reaper, (24) directory hierarchy, (25) export/import bundles, (26) metamodel catalog,
(27) multi-server workspace & session persistence, (28) presence richness, (29) preview update (dry-run).

What the build resolved from the options above:

- **do/undo stayed a real handle gap (Option 3's ⚠️), now confirmed with a reason.** Scene 7 wires it at the kit layer
  through a `CommandStackChangeRecorder` + `BasicCommandStack` + `SetCommand` over the generated feature literal
  `EXTLibraryPackage.Literals.BOOK__TITLE`. The finding sharpened: the command-stack recorder needs **no** suspend/resume
  bracketing (unlike the notification recorder the handle manages) because an applied update mutates the resource
  directly, not through a command — so do/undo is a genuinely *different edit surface* (execute a `Command` vs
  `edit(Consumer)`), and folding it in means a distinct command-stack `EmfWorkspace` flavor, not a new verb on the
  existing handle. That is the candidate extension this scene now motivates concretely.
- **Presence motivated a shipped SDK improvement, not just a drop to Jetty.** `LocalServer` gained a **`withPresence()`**
  builder option (scene 10) that hosts the node on embedded Jetty with a READ-gated WebSocket `PresenceHub`, instead of
  the default zero-dependency JDK host. It compiles in `repository-cli` with Jetty at `provided` scope; the sample
  supplies the Jetty runtime jars. Presence is also **more honest than the first sample's**: it runs against the real
  `RepositoryPresenceAuthorizer`, so the scene must have Ada (owner/ADMIN) `grantRole(proj, "bob", READER)` before Bob
  can announce — presence is genuinely READ-gated, not faked.
- **The breadth story (Option 4) is exercised, not just tabulated.** The core loop covers the `eOpposite` and
  containment; **scene 11** covers the rest, each re-read on a peer to prove it survives the neutral op round-trip: the
  `Library.people` **FeatureMap** (an `Employee` added through the typed `getEmployees()` view writes into the one group,
  which demultiplexes back into the typed views), **`VideoCassette.getCast()`** (a multi cross-ref with no `eOpposite`),
  and the unsettable **`BookCategory`** tri-state shown EMF-side — Vellum records feature *values*, not the set/unset
  flag, so the tri-state is a local EMF truth while the peer reads the final committed value (Option 4's "truthful edge",
  now demonstrated rather than described).
- **Two collaboration features the core loop omitted are now scenes 12–13, both confirming kit/service-level gaps.**
  Scene 12 exercises the **per-project ACL** against the *secured* HTTP port (the in-process seam the other in-JVM scenes
  use is deliberately unsecured): Ada owns the project as ADMIN on share, grants Bob READER (he reads, but a type-safe
  `push` is refused with `AccessDeniedException`), raises him to WRITER (the same edit commits), revokes him (checkout
  denied), and cannot revoke her own last ADMIN — the last-admin invariant, which surfaces over the wire as a 409
  (`CommitRejectedException`). Scene 13 forks a `second-edition` **branch**, diverges type-safely, and **merges it across
  into trunk** (the same operation algebra as an update aimed sideways: re-record the branch's changes since the fork
  over trunk head, survivors by `PreferLocalPolicy`, one merge commit). Neither is a handle verb — ACL grants go through
  `RepositoryHttpClient.grantRole/revokeRole/listGrants`, branching drops to the in-process `RepositoryService`
  (`createBranch` / `getChanges` / `Merger` / `commit`) — so both are further candidate handle extensions, exactly the
  usability signal the sample is built to produce.
- **Scene 14 upgrades scene 5's conflict resolution from a blanket policy to a per-element walk.** Where scene 5
  resolves one collision with a whole-merge `PreferLocalPolicy`, scene 14 sets up *two* independent collisions (both
  sides retitle the same `Book` and rename the same `Library`) and resolves them through an `InteractiveMergePolicy`:
  the SDK presents one `Decision` per conflicting element, and the prompt inspects the decision's element id to keep
  Bob's book title (`ACCEPT_LOCAL`) while yielding the library name to Ada (`ACCEPT_INCOMING`) — a mixed head no single
  policy can produce. Interactive resolution is a kit-level merge policy (not a handle verb) but composes cleanly with
  the handle's type-safe `resolve(policy)`; the blanket (scene 5) and interactive (scene 14) forms are kept as a
  deliberate contrast, the same simple-vs-rich pairing as the two samples themselves.
- **Scenes 15–19 exercise the remaining kit-level collaboration seams the core loop left at their defaults** — each a
  distinct usability signal, none yet a handle verb. Scene 15 shows the two declarative conflict-policy seams the tour
  otherwise ignores: a per-feature *detection* policy (`FeatureConflictPolicy`, hand-built *and* derived from the ecore
  via `mapper.conflictPolicy(pkg)`) that turns a duplicate `stock.title` into a hard conflict the default allows, and
  the project-scoped *resolution* store (`ConflictPolicyStore` / `ConflictPolicy.KEEP_MINE`, applied by `PolicyMerge`).
  Scene 16 puts the neutral `ModelValidator` + `Violation` gate into the tour (it previously appeared only in tests):
  `SynchronizationController.withPreCommitValidator` refuses a blank-title commit with `CommitResult.isInvalid()` and
  sends nothing (`RubricValidator` is the schema-driven implementation of the same seam). Scene 17 extends attachments
  into a *file* conflict — a two-sided `blobHash` collision recognised by `FileConflicts.detect` and resolved
  choose-side through a `MergeSession` + `FileConflictRenderer`. Scene 18 is the read-side complement to history:
  `changesBetween` diffs two versions, `ChangePackageInspector` summarises the change package, and `DiagnosticsRecorder`
  captures a traced span. Scene 19 adds realtime admission control: a `DeferWhileDirtyGuard` holds a live SSE update
  while the workspace is dirty and `retryDeferred()` applies it once clean — the mid-edit-protection scene 6 lacks.
  Detection is a neutral-operation concern, so scene 15 drives the `Merger` directly; the rest drop to the kit
  controller / gateways, exactly the layer the design note's operation→verb table predicts.
- **Scene 20 adds the pessimistic-locking sync — the one write verb the optimistic core loop never showed.** `push` /
  `update` are optimistic (commit-with-rebase, retried on a moved head); `sync(message)` is the pessimistic counterpart
  (spec §7.3): it takes a *server lock* on the project, does an update-then-commit *inside* the lock, and releases it
  (`acquireLock` → `update` → `commit` → `releaseLock`), so read-latest-then-write is one server-serialized step no
  other writer can interleave. Two asserted beats: an **at-head** `sync` commits atomically (`SYNCED`, a peer reads it)
  — the guarantee optimistic `push` can only *retry* toward — and a **stale** `sync` is **refused** (`CONFLICT`,
  committing nothing, releasing the lock: no silent lost update), recovered the ordinary way. The build clarified the
  honest edge: `sync` is a locked update-then-commit, *not* an auto-merger — its in-lock update uses the default
  `AbortOnHardConflictPolicy` and takes no policy argument, so any concurrent divergence against a pending edit surfaces
  as a conflict to resolve. The lock serializes writers; it does not merge them.
- **Scene 21 is the SDK extension scene 20 motivated — built through the seam, not just narrated.** Scene 20's honest
  edge (sync takes no policy, so a stale writer always conflicts) was itself the usability signal; scene 21 closes it. A
  new **`sync(message, policy)`** overload was threaded through the whole seam — `SynchronizationController.sync(log,
  policy)` (which routes the in-lock update through `merger.merge(…, policy, …)` instead of the abort-only detector),
  `SyncGateway` (a `default` delegating to the abort-only `sync` so existing fakes compile, overridden by
  `ControllerSyncGateway`), `RecorderManagedController`, `EmfWorkspaceProject`, and `WorkspaceProject`/`WorkspaceSdk`.
  `SyncResult` gained a **`MERGED`** status (and `isCommitted()`) distinct from a clean `SYNCED`, and `WorkspaceSdk.sync`
  now advances the local base on any committed outcome, not only `SYNCED`. The scene proves it: Bob moves the head, then
  a stale `ada.sync(msg, new PreferLocalPolicy())` returns `MERGED` — both disjoint edits committed atomically at one
  head under the lock, a peer reads both — where scene 20's default sync returned `CONFLICT`. This is the **atomic
  resolve-and-commit** optimistic `push` can only reach by retrying against a moving head. Per the design analysis, an
  `InteractiveMergePolicy` is **rejected** (it would hold the fleet-wide lock across user prompts), asserted in the
  scene and in `LockedSyncPolicyTest` (the seam-level cover: stale→`MERGED`, at-head→`SYNCED`, interactive→rejected).
  This makes sync a genuine handle verb with the same optimistic/pessimistic × abort/merge symmetry as `push`/`update`.
- **Scenes 22–26 are the platform/admin tier — every one genuinely backed, none a handle verb.** Each was confirmed
  end-to-end before it was built (no interface-only stubs to fake around). Scene 22 drives repository administration
  through the kit's `HttpRepositoryGateway`: `listProjects` (id + head), `details` → `RemoteProjectDetails`
  (author/message/branches/grants), and a doubly-guarded `deleteProject` (confirmation must equal the project id, caller
  must hold ADMINISTER). Scene 23 reproduces the desktop app's startup crash-reconciliation: the production
  `LocalServerReaper` is an Eclipse RCP bundle off this JDK-only classpath, but its whole decision and adoption delegate
  to reachable kit types, so the scene records a **real child process** and runs `OrphanPolicy.decide` → **REAP** (live
  ephemeral orphan killed, record cleared) / **STALE** (dead pid, record cleared) / **ADOPT** (live persistent server
  taken over in place via `LocalServerController.adopt`, no relaunch, then released). Scene 24 builds a
  `Fiction/Classics/Foundation` directory tree through the *neutral* `WorkspaceProject.dir()` → `DirectoryFacade` (the
  EMF handle has no `dir()`) — folders plus a `Model` node cross-referencing the seeded `Library` as its domain root —
  committed in one `push` because directory ops are ordinary versioned operations, then read back by path. Scene 25
  covers two offline exchange mechanisms: a digest-sealed **workspace bundle** (`WorkspaceSdk.export` → `importBundle`)
  that reopens with no server contact (a mismatched expected digest → `BundleIntegrityException`), and a **history
  bundle** (`RepositoryService.exportHistory`/`importHistory` via the unsecured `LocalServer.service()` seam — the
  `RepositoryGateway` variant throws on every reachable in-process gateway, so the sample uses the service directly).
  Scene 26 publishes the raw `extlibrary.ecore` to the content-addressed **metamodel catalog** (`publishMetamodel` →
  SHA-256 hash, idempotent) and fetches it back verbatim on another client, plus the per-project `uploadMetamodel`
  (ADMINISTER) / `downloadMetamodel` (READ) round-trip. One reachability note recorded by the build: the RCP reaper and
  the `RepositoryGateway` history bundle are the two capabilities whose *production* path is off the sample's classpath;
  both were demonstrated through the reachable equivalent (kit types for the former, the service seam for the latter),
  and named as such.
- **Scenes 27–28 add multi-server workspaces and presence richness — and one more truthful edge.** Scene 27 opens one
  `WorkspaceSdk` over a *dispatching* `ConnectionProvider` keyed by `server.id()`, shares a project on each of two
  in-process servers, and reopens the workspace to restore both server registrations and both project handles offline.
  Its honest edge is **session persistence**: the SDK's `login(…, remember)` boolean is a documented no-op (the token is
  memory-only, never written — §13.2), so the scene demonstrates the *real* "remember me" seam instead — an AES-GCM
  `EncryptedFileCredentialStore` that seals the secret at rest and, on a reopened store, restores the passphrase and
  re-authenticates a fresh client (the same seam the Eclipse workbench wires to "remember password"). Scene 28 exercises
  **presence richness** over the same Jetty WebSocket as scene 10: per-element granularity (two peers announce different
  elements; a `PresenceRegistry` answers `peersAt(element)`), character-level cursors (a caret offset encoded into the
  one opaque pointer via `PresenceLocation.caret(…).toPointer()` and read back through `cursorsAt` → `PresenceCursor` —
  Bob reads Ada's caret at offset 42, proving the richness needs no new wire or channel method), and the
  `SpeculativeShadow` uncommitted-edit overlay — which is a genuine but *standalone* lifecycle today (it binds to a
  future bidirectional frontier the commit-only socket does not provide), so the scene drives it by hand and says so.
  Between them, scenes 27–28 name two more honest edges (the no-op `remember` flag, the not-yet-wired shadow) exactly as
  the reaper and history-bundle scenes did.
- **Scene 29 adds the speculative `previewUpdate` (dry-run).** It answers "what would this incoming update change, and
  would it conflict?" *before* touching the workspace — `ConflictSurface.preview` merges on a `project.copy()` and
  returns a `MergePreview` (the `MergeResult.Status` it would reach, the `Decision`s it would face, the rebased pending
  it would produce). Like the directory scene it is a **neutral-handle** verb (`WorkspaceProject.previewUpdate`; the EMF
  handle exposes none), driven through the in-process `WorkspaceSdk`. Two beats each assert the preview foretells the
  real `update` *and* mutates nothing until the real apply: a disjoint incoming edit previews `MERGED` then applies to
  match, and a same-element collision previews `ABORTED` (with one decision) then really conflicts. Building it also
  re-surfaced Option 4's derived/volatile finding concretely — the disjoint edit had to move off `Writer.name` (derived,
  never projected to the neutral graph) onto the persisted `Library.name`, a small proof that the note's "derived
  features never enter the op stream" claim holds on the read side too.

One correction to the tables below: `BookCategory`'s generated literals use the `_LITERAL` suffix
(`BookCategory.SCIENCE_FICTION_LITERAL`), the bare names being the `int` constants — the prose above and the sample use
the literal form.

---

## The ask, and the one fact that makes it cheap

EMF developers want to see Vellum's Golden Paths exercised over the **full breadth** of EMF's rich metamodeling —
inheritance, abstract/interface types, enums (settable *and* unsettable), bidirectional `eOpposite`s, containment,
feature maps, cross-references without opposites, derived/volatile features — and they want the sample to read in
**type-safe generated model classes** so an edit is `book.setTitle("Dune")`, not `book.eSet(feature(bookClass,
"title"), "Dune")`.

The whole ask turns on one enabling fact, which is already true: **`EmfModelMapper` builds EObjects with
`EcoreUtil.create(eClass)`**, which routes through the metamodel's registered `EFactory`. So the moment the generated
`org.eclipse.emf.examples.extlibrary` package is on the classpath and registered, the mapper hands back real
`BookImpl` instances that cast to `Book` — **no change to Vellum is needed** for type-safe editing on the core loop.
Everything else in this note is a packaging decision layered on that fact.

The blocker today is only *reachability*: the generated Extended Library sources
([`repository-rcp/org.eclipse.emf.examples.library/src/org/eclipse/emf/examples/extlibrary/`](../../repository-rcp/org.eclipse.emf.examples.library/))
live inside a **Tycho/OSGi bundle**, unreachable from a plain-Maven, JDK-only module. That is exactly why the first
sample edits reflectively and builds its fixture inline. Unblock reachability and the type-safe sample follows.

## Why a second sample (not a rewrite of the first)

The [first EMF sample](emf-extlibrary-sample-app.md) is deliberately *low-level and reflective*: it drives
`ProjectSpace` + `SynchronizationController` + the kit gateways directly, and edits through
`eSet(feature(...), ...)`. That is the honest "here is what the platform actually does under the hood" teaching
artifact, and it should stay.

This sample is its complement: *high-level and type-safe*. It drives the Golden Paths handles and edits with generated
classes — "here is the recommended way to write this." **The pair is the pedagogy**: one shows the machinery, the other
shows the ergonomics, over the same metamodel a reader already knows. Replacing the first would lose the contrast that
makes either one legible.

## Option 1 — where the type-safe model comes from (the enabling decision)

Everything hinges on a plain-Maven module being able to `import org.eclipse.emf.examples.extlibrary.*`.

| Option | What it is | Trade-off |
|---|---|---|
| **A1 — Generate from the ecore** ✅ recommended | A new plain-Maven `vellum-sdk-emf-sample-model` module that runs EMF codegen from [`extlibrary.ecore`](../../repository-rcp/org.eclipse.emf.examples.library/model/) + its `.genmodel` (the `org.eclipse.emf` codegen mojo) | Single source of truth (the `.ecore`); JDK-only; reusable by the sample, the cookbook, and tests. Cost: wiring the codegen plugin. |
| **A2 — Vendor the generated sources** | Copy the already-generated `src/**/extlibrary/**` from the RCP bundle into a plain-Maven module, minus the OSGi manifest | Fastest; no plugin. Cost: two copies to keep in sync; EPL headers travel with the code. |
| **A3 — Reuse a published artifact** | Depend on an existing Maven artifact of the EMF library example | Zero maintenance *if* a clean one exists — but the Eclipse examples aren't reliably on Central in plain-Maven form; needs research, likely fails. |
| **A4 — Depend on the RCP bundle** | Point the sample at `org.eclipse.emf.examples.library` | Rejected: drags Tycho/OSGi/Eclipse runtime into a module whose whole point is "clone and run with a JDK." |

**Recommend A1 — and A1 is now what ships.** The module first landed as A2 (vendoring) while the codegen path was
unproven off an Eclipse runtime; it now generates from the `.genmodel` with [ModelForge](https://github.com/sdybiec/ModelForge)
(Cambium's `emf-codegen-maven-plugin` when this landed), which runs the EMF generator + JMerge in a
plain-Maven build with no Tycho/p2. One source of truth (`extlibrary.ecore`/`.genmodel`), JDK-only, reusable. The one
wrinkle the proof surfaced: the classic metamodel ships a single `@generated NOT` hand edit (`Writer.getName`/`setName`),
so the module generates **in place** over the committed `src/main/java` — JMerge refreshes the `@generated` methods and
leaves the hand edit alone — rather than into a throwaway `target/` dir, where there would be nothing for JMerge to
preserve. Regeneration is idempotent and opt-in (`mvn -Pemf-regen generate-sources`). Neither A1 nor A2 touches Vellum:
the model module registers `EXTLibraryPackage.eINSTANCE` and the mapper does the rest. The A1 proof also enabled the
**EDIT tier** (`vellum-sdk-emf-sample-edit`, `projectTypes=EDIT`) from the same `.genmodel`, generated **in place** over a
committed `src/main/java` on the same opt-in `emf-regen` workflow, so its `@generated NOT` hand edit
(`WriterItemProvider.getText`) survives regeneration just like the Model tier's; its `plugin.properties`/`icons/` are
committed under `src/main/resources`, and a `maven-clean` step in the profile strips the generator's stray flattened
copies of those (and the OSGi descriptors) back out of `src/main/java`. The one remaining wrinkle is the generated
`*EditPlugin`'s OSGi `Implementation` inner class, which needs `org.eclipse.core.runtime` at `provided` scope (dead code
standalone). The **EDITOR tier**
(`vellum-sdk-emf-sample-editor`, `projectTypes=EDITOR`) then completes the set — all three tiers generate from one
`.genmodel` off a plain-Maven build — but generate-only: the Editor's UI/workbench code compiles and runs only in the
Tycho RCP `.editor` bundle, so this module generates and verifies the sources without compiling them. That is the point
where the OSGi seam stops being incidental, and it is exactly the deeper RCP integration this proof unblocks. That
integration then landed on the generator side: the RCP `emf-codegen` harness (a bespoke ~100-line EMF `Generator`
driver) was replaced by the **same codegen plugin**, now ModelForge, regenerating the `org.eclipse.emf.examples.library` /
`.edit` / `.editor` bundles' Java **in place** (`mvn -f repository-rcp/emf-codegen/pom.xml -Pemf-regen generate-sources`)
so JMerge preserves their `@generated NOT` edits (`Writer.getName`/`setName` and `Library.getStock`/`getBooks`) — one
code generator now serves the whole repo, samples and RCP alike. The generated `EXTLibraryEditor` was already registered
and opened live against the Vellum `ProjectSpace` (`ModelEditorOpener`; `GeneratedEditorOpenTest`), so this closed the
loop from "the plugin can generate the Editor" to "the shipped RCP editor is produced by that plugin."

## Option 2 — packaging the sample

| Option | Shape | Note |
|---|---|---|
| **B1 — New sibling module** ✅ recommended | `vellum-sdk-emf-goldenpaths-sample`: a narrated `ExtendedLibraryGoldenPathsTour` + an asserting test, over the model module + `vellum-sdk-emf` + `repository-cli` (`LocalServer`) | Leaves the first, reflective tour intact as the "under the hood" companion; this is "the recommended way." |
| **B2 — A golden-paths track inside the first sample** | Add golden-path scenes alongside the reflective tour in one module | One module, but mixes two didactic messages and complicates the pom (model dep). |
| **B3 — Upgrade the cookbook's EMF recipe** | Rewrite the cookbook's `onboard-emf-model` recipe (and add a couple) to the generated classes | Cheap taster; the drift guard keeps it honest — but recipes are one-screenful, not a breadth showcase. |
| **B4 — A literate design note** | An "EMF Golden Paths" note that quotes the compiled tour, cookbook-style (drift-guarded) | The natural companion to B1 — prose that can't rot because it is quoted from asserted source. |

**Recommend B1 + B4**, with **B3** as a small taster (upgrade the one existing EMF recipe to type-safe, so the cookbook
and the tour agree on the idiom).

## Option 3 — the operations, and where each Golden Path stops

The type-safe model is *orthogonal* to which SDK layer drives each operation. This is the honest core of the note: the
handles cover the core loop cleanly; several operations still drop to the kit today, and that gap list is a **finding** —
exactly how the first sample's hand-rolled `Librarian` / `EmbeddedServer` revealed the abstractions the platform was
missing. This sample is, again, a usability test.

| Operation | Golden-path verb today | Reads (type-safe) |
|---|---|---|
| **login / session** | `LocalServer.login(user, pw)` → `ServerConnection.http(client)`; or `WorkspaceSdk.login` | — |
| **share** | `EmfWorkspace.of(conn).share("library", seed, ExtlibraryPackage.eINSTANCE, "seed")` | seed authored via `LibraryFactory.eINSTANCE.createLibrary()` |
| **checkout** | `EmfWorkspace.of(conn).checkout("library", ExtlibraryPackage.eINSTANCE)` | — |
| **commit / push** | `p.push("edit")` — commit-with-rebase, recorder managed | — |
| **update** | `p.update()` — recorder auto-suspended (footgun gone) | — |
| **conflict detect / resolve** | `p.update()` → `CONFLICT`, then `p.resolve(new PreferLocalPolicy())` | `assertEquals("Dune", book.getTitle())` |
| **outcomes** | `p.commit(msg).orThrow()` — throwing fast path | — |
| **live events** | `RemoteChangeWatch.onRemoteChange` / `awaitRemoteChange` over `LocalServer` HTTP | — |
| **do / undo** | ⚠️ **gap** — the EMF handle records via `NotificationChangeRecorder`; do/undo needs `CommandStackChangeRecorder` + an `EditingDomain` | typed `SetCommand.create(domain, book, TITLE, "Dune")` |
| **attachments / history** | ⚠️ **kit** — `BlobService` / `HttpHistoryGateway`, not yet handle verbs | model side typed, file/history side kit |
| **presence** | ⚠️ **Jetty** — `LocalServer` is JDK-only (no WebSocket); needs `JettyHttpServer.withPresence` | — |

The sample should use the handle for everything it covers and **drop to the layer each remaining operation lives at,
saying so** — each ⚠️ is a candidate extension of golden-paths Option 1 (fold events/blobs/history/presence, and a
command-stack editing flavor, onto the handle).

## Option 4 — what type-safety unlocks for the breadth story

Beyond readability, typed accessors make the *rich features* demonstrable in a way reflective `eSet` cannot — several
of them were only *described* in the first sample's prose (the "truthful edge" of scene 4b), and become one-line,
obviously-correct edits here:

| EMF feature | In ExtLibrary | Type-safe edit |
|---|---|---|
| Inheritance / abstract / interface | `Item`, `Lendable`, `CirculatingItem`, `Person` subtypes | ordinary subtype references, checked by the compiler |
| EEnum + **unsettable** tri-state | `BookCategory`; `Book.category` | `book.setCategory(BookCategory.SCIENCE_FICTION)`, then `book.unsetCategory()` / `book.isSetCategory()` |
| Bidirectional (`eOpposite`) | `Book.author` ↔ `Writer.books` | `book.setAuthor(w)` — `w.getBooks()` updates automatically |
| Containment (unordered, multi) | `Library.stock` / `books` / `writers` | `library.getBooks().add(book)` |
| FeatureMap / mixed content | `Library.people` group | `library.getPeople()` (the map) vs derived `library.getWriters()` |
| Cross-ref, no opposite, multi | `VideoCassette.cast` | `cassette.getCast().add(person)` — set-union merge in isolation |
| Derived / volatile | `Writer.name` | assert it never enters the pending op stream while `firstName`/`lastName` do |

Because the mapper is factory-based, the **seed is authored type-safely too**: create `Library` / `Book` / `Writer`
via `LibraryFactory`, add them to a `Resource`, `mapper.toProject(resource)` → a neutral `Project`, then `share` it —
type-safe end to end, from fixture to assertion.

## Considerations & pitfalls

- **No Vellum change for the core loop.** The mapper's `EcoreUtil.create` is factory-based; registering
  `ExtlibraryPackage.eINSTANCE` is the entire requirement. This is the cheap, load-bearing fact — protect it (don't
  add a bespoke typed-mapper path when the generic one already yields typed instances).
- **do/undo is a real handle gap.** Either demonstrate it through the low-level `CommandStackChangeRecorder` (honest,
  but off the golden path) or motivate an `EmfWorkspace` variant that records from an `EditingDomain` /
  `BasicCommandStack`. Let the sample force the choice rather than pre-deciding it.
- **Presence, blobs, and history aren't handle verbs yet.** Use the handle for the core loop and drop to the kit / Jetty
  for those, and name it — the sample is a usability test that measures the remaining reach of Option 1.
- **Keep it asserted and JDK-only** (presence excepted, exactly as the first sample). Typed reads make the assertions
  crisper: `assertEquals("Dune", book.getTitle())` instead of a reflective `eGet`.
- **Single source of truth + license.** Generate from the `.ecore`/`.genmodel` rather than hand-maintaining generated
  code; the Extended Library is Eclipse's EPL example, so carry its attribution into the model module.
- **Pair, don't replace.** The reflective tour teaches the spine; the type-safe tour teaches the ergonomic layer.
  Keeping both is more instructive than collapsing them, and the two must converge on the same server head for the same
  scenario — a nice cross-check if they ever share a fixture.
- **`@id` stability across bindings.** Type-safe editing changes nothing about identity: the mapper still keys on the
  resource id (`b0`, `w0`, …), so a typed edit and a reflective edit produce the *same* neutral operation — the sample
  can assert that equivalence if useful.

## Recommended shape

A1 (a generated `vellum-sdk-emf-sample-model` module) → B1 (a new `vellum-sdk-emf-goldenpaths-sample` with a narrated,
asserted, type-safe `ExtendedLibraryGoldenPathsTour`) → B4 (a drift-guarded literate note), with B3 as a small cookbook
taster. Drive the core loop through the handles (`EmfWorkspace` / `EmfWorkspaceProject` / `push` / `update` / `resolve`
/ `RemoteChangeWatch` / `orThrow`); show do/undo, attachments, history, and presence honestly at the layer they live
today, each flagged as a candidate handle extension. The proof it is the right shape will be the same as before: the
sample will tell us exactly which Golden-Path verbs EMF breadth still needs.

## Audited against the code

Read against `vellum-sdk-emf-goldenpaths-sample` per the [audit ledger](design-note-audit-ledger.md).

**One finding, and it is the mirror image of the usual one.** The Status line said "19-scene"; the tour runs
**29**. Every scene from 20 to 29 — pessimistic locking, the SDK extension it motivated, repository
administration, local-server adoption, the directory hierarchy, export/import bundles, the metamodel catalog,
multi-server workspaces, presence richness, and `previewUpdate` — is documented *in this note's own body*, at
length, with the design rationale for each.

Sharper than a lag: **the note disagreed with itself.** Seventy lines below the Status line, the Realized
section opens "**Twenty-nine asserted scenes**". One document, two counts, spelled differently enough that no
search for `19` would surface the pair. This is the third self-contradicting count in the sweep — after
`transport-package-structure.md`'s 5-vs-6-vs-9 and `server-package-structure.md`'s five-vs-six — and the
pattern is now firm enough to state as a rule: **a quantity written in two places will eventually disagree,
and writing one of them in words hides the disagreement from the grep that would have caught it.**

That is worth separating from the other count defects in this sweep. In `server-package-structure.md` and
`reservation-conflict-detection.md` the body had gone stale and the reader was misled about the substance.
Here the substance is complete and current; a single number at the top disagreed with the twenty paragraphs
below it. **The summary is the part most likely to rot, because it is the part that has to change every time
anything else does** — and it is also the part most readers stop at.

Everything else held: `ExtendedLibraryGoldenPathsTour` and `ExtendedLibraryGoldenPathsTourTest` exist as
named, the tour's own class javadoc tracks the scene groups accurately, and the type-safe model module is
where the note says it is.
