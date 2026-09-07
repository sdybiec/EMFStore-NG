# A sample EMF application over the Workspace SDK (Extended Library)

**Status:** design note + **built** (`vellum-sdk-emf-sample`, all ten scenes running and asserted — see
[§Realized](#realized--vellum-sdk-emf-sample)). Options and considerations for a runnable sample that shows an EMF developer the
*whole* Vellum offline collaboration loop — share, checkout, offline edit, commit, update, conflict detection and
resolution, live events, do/undo, attachments, history — driven through the [`WorkspaceSdk`](../../repository-client/src/main/java/com/humanfactor/emf/repository/client/workspace/WorkspaceSdk.java)
façade and the EMF binding, using the classic **Extended Library** metamodel so that every rich EMF metamodeling
feature (inheritance, enums, bidirectional references, containment, feature maps, unsettable/derived features) rides the
same path. The key finding, as with the SDK itself: **most of the pieces already exist** — the work is to compose them
into one narrated, self-contained program (and to decide where it lives and how much it asserts).

**Related:** [vellum-sdk.md](vellum-sdk.md) (the façade and its example gallery, §3.3),
[tier-a-client.md](tier-a-client.md) (the recorder backends and merge policies),
[jsonld-model-mapper-seam.md](jsonld-model-mapper-seam.md) / ADR 0008 (the `ModelMapper` seam EMF is one binding of),
[offline-torture-test-harness.md](offline-torture-test-harness.md) (the EMF-driven convergence coverage this sample is
the human-readable face of). The master spec §7 (sync), §8 (conflict), §9 (merge), §11 (workspace) state the contracts
the sample demonstrates.

---

## What "full breadth" has to mean

A convincing sample has to hit two coverage axes at once — the **EMF metamodeling features** the Extended Library
exercises, and the **Vellum operations** an offline-first client provides — and it earns its keep only when the two
*cross*: every rich EMF feature is touched by an edit that then flows through commit, update, and merge.

**EMF features the Extended Library already exercises** (from
[`extlibrary.ecore`](../../repository-rcp/org.eclipse.emf.examples.library/model/extlibrary.ecore)):

| EMF feature | Where in ExtLibrary | Neutral op / behavior it drives |
|---|---|---|
| Inheritance, abstract, interface, multiple supertypes | `Item`/`Lendable`/`CirculatingItem`, `Person`→`Writer`/`Borrower`/`Employee` | type fidelity through map/round-trip |
| EEnum (with explicit values, unsettable) | `BookCategory` (Mystery/ScienceFiction/Biography); `Book.category` `unsettable` | enum attribute + set/unset ops |
| Scalar attributes + defaults + multiplicity | `Book.pages` (EInt, default 100), `Item.publicationDate` (EDate), `AudioVisualItem.damaged` (EBoolean), `lowerBound=1` on `Book.author` etc. | attribute ops, required-feature validation |
| Containment, unordered, multi-valued | `Library.stock` (`ordered=false`, `[*]`) | create/delete under a container; move |
| Bidirectional reference (`eOpposite`) | `Book.author` ↔ `Writer.books`; `Lendable.borrowers` ↔ `Borrower.borrowed` | single/multi reference ops with opposite maintenance |
| Self-referential containment opposite | `Library.branches` ↔ `Library.parentBranch` | nested containment moves |
| Cross-reference, no opposite, multi-valued | `VideoCassette.cast` (`[*]`), `Employee.manager`, `BookOnTape.reader` | multi-reference set-union merge in isolation (no opposite to double-maintain) |
| FeatureMap / mixed content | `Library.people` group with `writers`/`employees`/`borrowers` members (`volatile`/`transient`/`derived`) | `FeatureMapOperation` (+ move) |
| Derived / volatile features | `Writer.name` (derived from first/last), `Library.books` (subset of `stock`) | must *not* leak into the operation stream |

**Vellum operations to demonstrate** (all reachable, see the API inventory below):

| Operation | Entry point |
|---|---|
| open workspace, add server, login | `WorkspaceSdk.open` / `addServer` / `login` |
| map + share | `EmfModelMapper.toStructuredProject` → `WorkspaceSdk.share` |
| checkout (two clients) | `WorkspaceSdk.checkout` → `EmfModelMapper.toResource` → `EmfProject` |
| offline edit | a `ChangeRecorder` on the checked-out `ProjectSpace` |
| commit / update / locked sync | `WorkspaceSdk.commit` / `update(policy)` / `sync` |
| conflict detection + resolution | `WorkspaceSdk.conflicts` / `previewUpdate`; `MergeSession`; a `HeadlessMergePolicy` |
| live auto-update | `AutoUpdater` + `SseCommitNotifier` (`RemoteCommitNotifier`) |
| do / undo | `CommandStackChangeRecorder` over an EMF `CommandStack` |
| attachments (blobs) | `WorkspaceSdk.dir` + `BlobService.attach` |
| presence ("also here") | `PresenceManager` |
| history, tag, revert | `HistoryGateway` + `WorkspaceSdk.checkoutVersion` |

## The one enabling fact — most of this is already built

Before proposing new code, the note the SDK itself made applies here: the sample is **assembly, not construction**. What
exists:

- **A deterministic, seeded Extended Library generator.** [`ExtendedLibraryGenerator.populate(Resource)`](../../repository-rcp/com.vellum.workbench.samples.extlibrary/src/) already
  builds a rich, reproducible model that *deliberately* exercises the feature map (`people`), both `eOpposite`s, the enum,
  and the cross-references, from a `GeneratorParameters(seed, …)`. It is the ready-made fixture.
- **A mapper round-trip proof.** `ExtendedLibraryRoundTripTest` shows EMF → neutral `Project` → EMF preserving the
  feature map, opposites, enum, unsettable `category`, cross-refs, and self-referential containment. The fidelity claim
  is already pinned.
- **The whole EMF sync loop, as asserted tests.** The [`it/example/`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/example/)
  gallery is the SDK's runnable-example set (vellum-sdk.md §3.3): `EmfOnboardingOverKitTest` (map→share→checkout→edit→commit→update
  over real HTTP), `ShareThenEditThenCommitOverHttpTest`, `EditorAddDeleteCommitTest`, `ConflictResolutionSyncTest`,
  `OfflineReconnectSyncTest`, `AutoUpdateOverSseTest`, `RealtimeSyncOverJettyTest`, `WorkbenchAttachmentsOverHttpTest`,
  and `EditingDomainSyncOverJettyTest` (the **`CommandStackChangeRecorder` do/undo** path). `EmfDrivenConvergenceTest`
  (torture) proves two-client convergence for attributes, single refs, and multi-valued set-union refs.
- **The RCP walkthrough.** The workbench already ships a "Generate Extended Library…" command that maps the generated
  model to a durable local project and offers to Share it, then drops into commit/update/merge/history/permissions — an
  *interactive* end-to-end demo. `com.vellum.workbench.tests` drives ExtLibrary through share/commit/history/export/permissions/TLS live.

So the gap is **not** capability — it is a single, linear, *narrated* artifact aimed at an EMF developer who wants to
read one file top-to-bottom and see the whole story with the Extended Library they already know. Every option below is a
way to package that.

## Option 1 — form and home

Where the sample lives sets its audience and how it's verified.

- **A. A runnable sample module** (`vellum-sdk-emf-sample`, or a class under `repository-clientkit-samples`) with a
  `public static void main` that runs the whole narrative headless and prints a transcript. *This is the "clone and
  run" artifact EMF developers ask for.* Pairs with a `main`-invoking test so CI keeps it honest. Self-contained: embeds
  its own server (Option 3).
- **B. An asserted example gallery** — one JUnit class per feature, like `it/example/`. Executable, CI-verified, and it
  already half-exists; but a developer reads tests differently than a program, and assertions crowd out narration.
- **C. An RCP walkthrough** — extend the existing "Generate Extended Library" flow into a guided tour. Highest fidelity
  to a real tool, but couples the sample to SWT/Eclipse and can't be a headless quickstart.
- **D. A literate tutorial** — a Markdown walkthrough (`docs/`) that embeds real, compiled snippets pulled from A or B,
  so prose and code can't drift.

These compose: the strongest deliverable is **A (a narrated headless `main`) + a thin asserting test + D (a README that
quotes A)**, with B's existing gallery cited as the per-feature deep-dives and C as the interactive counterpart. One
story, three reading depths, no duplicated logic.

## Option 2 — the edit driver (and the do/undo story)

An EMF app edits through **EMF**, not the neutral `ApiChangeRecorder` the façade's `edit()` returns. Three EMF
[`ChangeRecorder`](../../repository-clientkit-emf/src/main/java/com/humanfactor/emf/repository/clientkit/emf/) backends
translate ordinary EMF mutation into the operation algebra; pick per scene:

- **`NotificationChangeRecorder`** — plain `eSet` / `EcoreUtil.create` / `EList` edits on a live `XMIResource`. The
  default, closest to "just edit the model." Use it for the offline-edit, commit, and merge scenes.
- **`CommandStackChangeRecorder`** — listens on an EMF `CommandStack` (EMF.Edit / `AdapterFactoryEditingDomain`), one
  `Command` → one composite operation. **This is the do/undo demonstration**: `execute` a `SetCommand`/`AddCommand`,
  then `undo()`/`redo()`, and the ExtLibrary `.edit` item providers give it a real editing domain to run on (exactly
  the `EditingDomainSyncOverJettyTest` pattern).

  **Undo removes what the command recorded; it does not record the inverse.** The pending count over do/undo/redo is
  `1 → 0 → 1`. This section used to say undo was "literally operation reversal" — the inverse notifications were
  translated and appended, the log grew `[op, inverse]`, and the commit path canonized the pair away. That is correct
  only as far as `reverse()` equality holds for every operation shape, and it does not for a rebased index-bearing
  operation: the ordered-list divergence the torture harness found. Popping asks a smaller question — is the top of
  the log the entry this command produced? — and never compares two operations for cancellation.
- **`TransactionalChangeRecorder`** — records the *net* change of an EMF-Transaction as one canonized composite. Worth a
  brief scene for coalescing, but secondary.

Featuring all three (Notification for the main loop, CommandStack for do/undo, a short Transactional aside) is itself
part of "full breadth" — it shows the same operation algebra underneath every EMF editing style.

## Option 3 — the server substrate

The sample needs a server and (for the two-client scenes) two clients. There is a ladder, cheapest first; the sample can
climb it as the story demands:

- **In-process `RepositoryService`** (`new RepositoryService(new InMemoryPersistenceProvider())`) — two clients call
  `share`/`checkout`/`commit`/`update` directly. Fastest, fully deterministic, no wire, no auth. Ideal for the
  offline-edit / commit / **conflict-and-merge** scenes where determinism matters most.
- **The façade over an in-process connection** — two `WorkspaceSdk.open(root, provider)` instances (alice/bob roots)
  against one shared service via `ConnectionProvider → InProcessServerConnection.of(service)` (the `WorkspaceSdkTest`
  pattern). Keeps the *façade* front-and-center while staying wire-free.
- **An embedded `RepositoryHttpServer`** over a `SecuredRepositoryService` on port 0, clients are logged-in
  `RepositoryHttpClient`s. Required for the scenes that only exist on the wire: **SSE live auto-update**, session
  re-auth, **blob upload**, and **presence**. The `EmfOnboardingOverKitTest` / `WorkbenchAttachmentsOverHttpTest`
  wiring is the template.
- **Jetty Hessian** — an alternative RPC substrate; only if the sample wants to show transport pluggability.

Recommendation: run the **deterministic scenes in-process behind the façade**, and switch to an **embedded HTTP server**
for the live-events / presence / blob scenes — a single program that starts an in-JVM Jetty on port 0, so it is still
"clone and run" with no external setup.

## Option 4 — the scenario and the feature mapping

Give it a story, because a story is what a developer remembers. **Two librarians, Ada and Bob, curate one shared
Extended Library.** Each Vellum operation is a concrete ExtLibrary edit, chosen so a rich EMF feature rides it:

1. **Provision & share.** Ada generates the seeded library (`ExtendedLibraryGenerator`), maps it
   (`toStructuredProject`), and `share`s it. *(Covers: the whole metamodel — enum, feature map, opposites — through the
   share codec.)*
2. **Two checkouts.** Ada and Bob both `checkout` into write-through `EmfProject`s. *(Covers: checkout + re-materialization.)*
3. **Offline divergence.** Both go offline and edit: Ada adds a `Book` to `stock` and sets its `author` (a `Writer`),
   auto-maintaining the `Writer.books` opposite; Bob edits a different `Book`'s `pages` and adds a `VideoCassette` with
   a `cast`. *(Covers: containment create, bidirectional single-ref, scalar attribute, no-opposite multi-ref.)*
4. **Clean commit + update.** Ada commits; Bob `update`s and sees Ada's book — no conflict (disjoint features).
   *(Covers: commit, rebase-free update, opposite reconstruction on the receiver.)*
5. **A real conflict, resolved three ways.** Both retitle the *same* `Book` (or both reassign its single `author`)
   offline. Bob commits first; Ada's `update` returns `CONFLICT`. Show `conflicts()` / `previewUpdate`, then resolve
   the same inbox under `PreferLocalPolicy`, `PreferIncomingPolicy`, and an `InteractiveMergePolicy` /`MergeSession`
   (accept-local / accept-incoming per row). *(Covers: detection, the merge policies, interactive resolution.)*
6. **Live auto-update.** Over the embedded HTTP server, Bob attaches an `AutoUpdater` (SSE `RemoteCommitNotifier`);
   Ada commits a `BookCategory` change; Bob's replica updates itself and fires an `AutoUpdateEvent`. *(Covers: realtime
   events, enum attribute over the wire.)*
7. **Do / undo.** Ada edits through a `CommandStack` (`CommandStackChangeRecorder`): `AddCommand` a branch library
   (`Library.branches`, self-referential containment), then `undo()`/`redo()`. *(Covers: command-driven editing,
   operation-reversal, nested containment.)*
8. **Attachment.** Ada attaches a cover image blob to a `Book` via `dir()` + `BlobService.attach`, commits, Bob opens
   it. *(Covers: file nodes + blob transport.)*
9. **History & revert.** Show `HistoryGateway.history` / `tag` the shared version, then `checkoutVersion` to revisit an
   earlier state. *(Covers: history browsing, tags, historical checkout.)*
10. **Presence (optional).** Both `announceHere` on the same `Library`; each sees the other via `PresenceManager`.

## Option 5 — wiring the façade to EMF (the one real seam to get right)

The `WorkspaceSdk` façade is **metamodel-agnostic** by design: `share(…, Project initial)` takes a neutral project,
`edit()` hands back a neutral `ApiChangeRecorder`, and there is deliberately **no `EmfWorkspaceSdk`**. The EMF binding
layers onto the `ProjectSpace` the façade hands back (`share`/`checkout`/`use` all return one): materialize it with
`EmfModelMapper.toResource`, wrap it as an `EmfProject`, and `install` an EMF `ChangeRecorder` on that space. Then
`sdk.commit(localName, msg)` commits the operations the recorder captured — the façade drives the *lifecycle*, the EMF
recorder drives the *edits*.

The one sharp edge, which the sample must show correctly (and which the note should call out as the lesson): when
`update()`/`resolve()` applies an incoming span to a **live write-through `EmfProject`**, the notification recorder will
otherwise echo those applied changes back as new local edits. The `it/example` tests handle this by **suspending the
recorder around the update** (`recorder.suspend()` / `resume()`). A sample that uses the façade's one-call `update()`
must bracket it with suspend/resume, or drive at the `SynchronizationController` level (as the gallery tests do) where
the bracketing is explicit. This is the single most important thing to get right — and demonstrating it *is* value,
because every real EMF integrator hits it.

(A secondary, already-documented caveat from the torture work's finding #4: replaying a merge's multi-valued reference
add onto a live `EmfProject` whose reference has an `eOpposite` can double-maintain the opposite. The sample sidesteps
it deliberately by using the **no-opposite** `VideoCassette.cast` for the concurrent multi-ref merge scene and the
plain single-ref `Book.author` for the opposite-maintenance scene — isolating each concern, and matching how
`EmfDrivenConvergenceTest` scopes it.)

## Option 6 — determinism, coverage completeness, and CI

The sample is only trustworthy if it *runs green* and stays that way:

- **Determinism.** Reuse the seeded `GeneratorParameters(seed)`; supply explicit `LogMessage` instants and stable
  `ModelElementId`s (never `Instant.now()` / random UUIDs); stay on the `LinkedHashMap`-backed structures. Keep the
  deterministic scenes in-process; confine the genuinely async scenes (SSE auto-update, presence) to the HTTP substrate
  and assert on a latch/await, not a sleep — the `AutoUpdateOverSseTest` discipline.
- **A coverage assertion.** Fold in the [`ConvergenceOracle`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/torture/) statics
  (or a subset): after the two-client scenes drain, assert both EMF replicas re-map to the same neutral `Project` and
  equal the server head, referentially consistent. That turns the narrative into a regression test for free.
- **A feature-coverage checklist** in the test: assert the run actually touched each row of the EMF-feature table
  (an enum set/unset, a feature-map member add, an opposite pair, a containment move, a no-opposite multi-ref) — so
  "full breadth" is enforced, not just claimed.

## Recommended shape

A single new **`vellum-sdk-emf-sample`** module (depending only on the `vellum-sdk-emf` aggregate) containing:

1. **`ExtendedLibraryTour`** — a narrated `main` that runs Option 4's ten scenes: deterministic scenes 1–5, 7, 9
   in-process behind two `WorkspaceSdk` façades; scenes 6, 8, 10 after starting an in-JVM `RepositoryHttpServer` on
   port 0. It reuses `ExtendedLibraryGenerator` for the fixture and prints a readable transcript of each step and its
   result. Heavily commented as narration.
2. **`ExtendedLibraryTourTest`** — invokes the tour, asserts convergence via the oracle and the feature-coverage
   checklist, so CI guards the sample.
3. **`README.md`** — a literate walkthrough that *quotes the compiled `ExtendedLibraryTour` source* section by section,
   with the EMF-feature ↔ Vellum-operation mapping table, and links to the `it/example` gallery for per-feature depth
   and to the RCP "Generate Extended Library" flow for the interactive version.

**Build order.** Start with the deterministic in-process spine (scenes 1–5, 7, 9) + the convergence assertion — that is
the highest-value, flake-free core and it exercises the whole operation algebra with the Extended Library. Then layer
the HTTP-substrate scenes (live auto-update, blobs, presence) as a second pass, gated the same way the async tiers are.
Keep it distinct from the `it/example` gallery: that suite is the *asserted* per-feature reference; this module is the
*narrated* end-to-end story an EMF developer reads first.

## Realized — `vellum-sdk-emf-sample`

Built as the [`vellum-sdk-emf-sample`](../../vellum-sdk-emf-sample/) module (an `ExtendedLibraryTour` narrated `main`
+ an asserting `ExtendedLibraryTourTest` + a literate `README`), wired into the reactor. **All ten scenes run and are
asserted**, so the tour doubles as a regression test:

1–4 provision + share, two checkouts, offline divergence, and **commit-with-rebase convergence** (both EMF replicas
re-map to the same neutral `Project` and equal the server head); **5** conflict detection + keep-local / take-incoming /
interactive resolution; **6** live SSE auto-update; **7** EMF command-stack **do/undo**; **8** blob attachments; **9**
history / tags / historical checkout; **10** presence over a real WebSocket ("also here"). The narrated run prints a
one-line transcript per scene.

Where the build refined the plan:

- **Substrate split, as recommended.** Scenes 1–5 and 7 run in-process for determinism; 6/8/9 over one embedded
  `RepositoryHttpServer` (secured, port 0, in-memory blob store, SSE); 10 over an embedded `JettyHttpServer` with a
  `PresenceHub` — the JDK HTTP server has no WebSocket, so presence needs Jetty (and the sample supplies the runtime
  Jetty stack, since `repository-server` keeps it `provided`). Still "clone and run" with only a JDK.
- **The SDK spine, not the `WorkspaceSdk` façade.** The EMF write-through path needs the recorder installed on the
  `ProjectSpace` the actor edits, so the tour drives `ProjectSpace` + `SynchronizationController` (and the kit
  `ControllerSyncGateway` for the HTTP scenes) directly — the layer the façade delegates to — rather than
  `WorkspaceSdk` + `InProcessServerConnection`. The façade remains the documented top-level entry; this is the honest
  wiring an EMF integrator uses, and it makes the **recorder-suspension seam** (Option 5) visible.
- **The fixture is built inline, not via `ExtendedLibraryGenerator`.** That generator lives in a Tycho/OSGi bundle
  (`com.vellum.workbench.samples.extlibrary`), unreachable from a plain-Maven module, so the tour loads
  `extlibrary.ecore` dynamically and builds a small deterministic library reflectively.
- **The trickier breadth is now edited live (scene 4b).** Beyond the load-bearing features (containment, the
  `Book.author`↔`Writer.books` opposite, scalar attributes, create, title/merge), a dedicated scene reflectively edits
  and commits the `BookCategory` **enum** (set a literal, then commit a change to another; the `unsettable` tri-state
  shown EMF-side via `eIsSet`/`eUnset`), a Writer added through the `Library.people` **FeatureMap** group, and asserts
  the `derived`/`volatile` `Writer.name` never crosses into the neutral operation model. A truthful edge surfaced:
  **the neutral operation model tracks feature values, not EMF's set/unset tri-state**, so unsettable-ness is shown
  EMF-side rather than as a "cleared at head" commit; `ExtendedLibraryRoundTripTest` still pins the finer map fidelity
  (feature-map ordering, unset-state preservation) a single live edit does not cover.

## Considerations & pitfalls

- **Reuse, don't re-fixture.** The seeded `ExtendedLibraryGenerator` and `ExtendedLibraryRoundTripTest` already prove
  the model and its mapping; the sample cites them rather than re-deriving a fixture.
- **The recorder-suspension seam (Option 5) is the load-bearing lesson** — get it visibly right, because it is the
  first thing a real EMF integrator trips on.
- **Opposite-maintained multi-refs are scoped out of the merge scene on purpose** (finding #4); the sample uses
  `VideoCassette.cast` for concurrent multi-ref and single `Book.author` for opposite maintenance, and says why.
- **Derived/volatile features (`Writer.name`, `Library.books`) must never appear in the operation stream** — assert the
  pending log after a derived-feature read is empty, so the sample doubles as a guard that the translator ignores them.
- **No LWW policy exists by that name** — "last-writer-wins"-style resolution is `SynthesizingMergePolicy` / value
  synthesis, or an `InteractiveMergePolicy` fed a timestamp rule; the sample should name the real policies
  (`PreferLocalPolicy`, `PreferIncomingPolicy`, `InteractiveMergePolicy`, `JoinMergePolicy`).
- **Keep it headless and dependency-light** — the `main` embeds its server, so "clone and run" needs only a JDK; the RCP
  tour stays the separate, richer, interactive counterpart.
- **One story, three depths** — the narrated `main`, the asserting test, and the README that quotes it — so prose and
  code cannot drift, and CI keeps the whole sample honest.
