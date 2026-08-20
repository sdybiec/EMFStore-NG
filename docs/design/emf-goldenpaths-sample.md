# EMF Golden Paths — a type-safe Extended Library sample over the Workspace SDK

**Status:** design note (proposed). Options and considerations for a second EMF sample that drives Vellum's offline
collaboration loop through the **built Golden Paths** convenience layer — `EmfWorkspace` / `EmfWorkspaceProject`,
`LocalServer`, `RemoteChangeWatch`, `orThrow` — rather than the low-level spine, and edits with the **type-safe
generated classes** of the classic Extended Library metamodel so the code reads the way an EMF developer thinks
(`book.setAuthor(writer)`, `book.setCategory(BookCategory.SCIENCE_FICTION)`), not through reflection.

**Related:** [vellum-sdk-golden-paths.md](vellum-sdk-golden-paths.md) (the six-option convenience layer this sample
exercises — all built), [emf-extlibrary-sample-app.md](emf-extlibrary-sample-app.md) (the *first* EMF sample, which
drives the raw spine reflectively — the companion this one pairs with), [vellum-sdk-cookbook.md](vellum-sdk-cookbook.md)
(the drift-guarded recipe discipline this note's literate form reuses), [vellum-sdk.md](vellum-sdk.md) (the SDK façade),
[ADR 0008](../adr/) (the metamodel-mapping contract).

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

**Recommend A1.** Generate into a small model module — one source of truth (the `.ecore`), JDK-only, and reusable. A2
is the pragmatic fallback if the codegen mojo proves fiddly. Neither touches Vellum: the model module registers
`ExtlibraryPackage.eINSTANCE` and the mapper does the rest.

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
