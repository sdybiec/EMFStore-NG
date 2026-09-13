# The tour-scene ↔ browser matrix — a product-completeness view

Every other coverage view in this repository is a **route view**: it asks whether a verb, an endpoint or a seam has
a browser counterpart. [`vellum-web-sdk-reference.md`](../vellum-web-sdk-reference.md) maps `WorkspaceSdk`'s methods
one by one; [`verification-map.md`](verification-map.md) maps tiers to the checks that run them; the conformance
TCK maps each seam to a contract. All three are organised by **API surface**.

This one is organised by **scenario**. The rows are the scenes of the Java tours — which are already a de facto
feature enumeration, written to demonstrate what the product does rather than what its interfaces are — and each
asks a different question: *can a user do this in a browser, and is there something that proves it?*

The distinction is not academic. A route view is satisfied when every verb a scene touches exists. A scene can
still be undoable in a browser while every one of its verbs is present, because the scene needs them **composed**,
or needs one more thing nobody enumerated. Attachments are the precedent: scene 8 (attach a file) and scene 17
(resolve an attachment *conflict*) sit next to each other in the Java tour, share a route surface, and have
different answers here — which is how that gap surfaced in the first place.

## The two axes

**Scenes** come from the two tours, and this document's scene list is guarded against them
([`TourSceneMatrixTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/docs/TourSceneMatrixTest.java)):
adding a scene to a tour without adding a row here fails the build. The *status* column is a judgement and cannot
be guarded; the *enumeration* is mechanical and is.

- Scenes 1–4b — [`ExtendedLibraryTour`](../../vellum-sdk-emf-sample/src/main/java/com/humanfactor/emf/repository/sample/extlibrary/ExtendedLibraryTour.java) (the core loop)
- Scenes 5–29 — [`ExtendedLibraryGoldenPathsTour`](../../vellum-sdk-emf-goldenpaths-sample/src/main/java/com/humanfactor/emf/repository/sample/extlibrary/goldenpaths/ExtendedLibraryGoldenPathsTour.java)

**Status** is about the scenario, not the API:

| Mark | Meaning |
| --- | --- |
| ✅ | A browser path exists **and** a named browser exercise drives this scene. |
| ◐ | The API exists; no browser exercise composes the scene, or it is covered only in part. |
| ⬜ | **Gap** — no browser equivalent. A user cannot do this in a browser today. |
| 🚫 | Not applicable to a browser by nature (a local OS process, a filesystem root). |

## The matrix

| Scene | What it demonstrates | Browser path | Status | Evidence |
| --- | --- | --- | --- | --- |
| 1 | Provision a seeded project and share it | `ws.share(initial, message?)` | ✅ | `run-live-loop.mjs`, `run-browser-storage.mjs` |
| 2 | Two users check out into write-through workspaces | `ws.checkout()` | ✅ | `run-browser-storage.mjs` (A), `run-multi-process.mjs` |
| 3 | Go offline and edit, colliding and disjoint | `ws.edit(ops)` over the OPFS pending log | ✅ | `run-browser-storage.mjs`, `run-multi-process.mjs` |
| 4 | Optimistic commit with rebase, then drain to one head | `ws.commit` / `commitWithRebase` / `drain` | ✅ | `run-live-loop.mjs`, `run-multi-process.mjs` |
| 4b | The trickier EMF metamodeling features through the sync loop | the eleven operation families over the neutral model | ◐ | All three browser torture tiers (engine-soak, browser-storage, multi-process) drive **all eleven** families `WireCodec` encodes; the Java parity corpus's floor still requires six, so the other five cross the transpile boundary in the torture tiers only. The browser has **no EMF binding** — no `EObject`, no write-through `EPackage`. The families are the wire, not the metamodel. |
| 5 | Conflict detection and resolution | `ws.conflicts()` / `ws.resolve(policy)` | ✅ | `run-spa-conflict.mjs`, `run-parity-conflicts.mjs` |
| 6 | Live auto-update over SSE | `VersionEventStream` + `AutoUpdater` | ✅ | `run-spa-two-client.mjs`, `run-realtime-contract.mjs` |
| 7 | Do / undo through an EMF.Edit command stack | — | ⬜ | No command stack in any browser package. `ws.revertLocal` is "discard my local changes", which is a different verb: it drops the pending log wholesale rather than stepping an edit history. |
| 8 | Attachments (content-addressed blobs) | `AttachmentService` over `client.blobs` | ✅ | `run-blob-contract.mjs` (9), `run-multi-process.mjs` (4 clauses) |
| 9 | History, tags, and revert | `client.history` | ✅ | `run-gateway-contract.mjs`, `run-tags.mjs` |
| 10 | Presence ("also here") over a WebSocket | `PresenceSession` | ✅ | `run-spa-presence.mjs`, `run-realtime-contract.mjs`, `run-multi-process.mjs` |
| 11 | Rich-metamodel breadth (FeatureMap, no-opposite cross-ref, unsettable enum) | the eleven families | ◐ | Same qualifier as 4b: the *operations* round-trip, the EMF constructs that motivate them have no browser representation. |
| 12 | Access control (READER/WRITER/ADMIN, revocation, last-admin) | `client.acl` | ✅ | `run-gateway-contract.mjs`, `run-multi-process.mjs` (grants) |
| 13 | Branch and merge | `ws.createBranch` / `ws.mergeFrom` | ✅ | `run-browser-storage.mjs` (D), `run-multi-process.mjs` (branch contention), `run-endpoint-contract.mjs` |
| 14 | Interactive conflict inbox — walk decisions, choose per element | `ws.conflicts()` → per-decision resolve | ✅ | `run-parity-conflicts.mjs` (18 checks over the transpiled engine) |
| 15 | Declarative / custom conflict policy | `workspace/settings.ts` conflict policy | ◐ | The setting exists and is stored; no browser exercise drives a merge *through* a configured policy. |
| 16 | Model validation before commit | — | ⬜ | No `ModelValidator` / `Violation` in any browser package. A browser client cannot refuse a commit on a schema rule; the Java tour's pre-commit gate has no counterpart. |
| 17 | File / attachment conflict (choose-side) | — | ⬜ | Attachments round-trip (scene 8) but nothing renders or resolves a *conflict* between two versions of one attachment. No `FileConflict*` in any browser package. |
| 18 | Version diffing and diagnostics | `DiagnosticsRecorder`; `endpoint.changes` span | ◐ | The sync trace is present and documented. Diffing two arbitrary versions for a reader is not composed anywhere. |
| 19 | Realtime admission control | `AutoUpdater`'s admission gate | ◐ | The gate is a real injectable hook (defaults to always-admit) with unit tests; no live browser exercise defers an update on a dirty workspace. |
| 20 | Pessimistic-locking sync (locked update-then-commit) | `endpoint` lock verbs | ◐ | Locks are exercised at the transport level by the endpoint contract; no browser exercise drives the locked *workspace* flow. |
| 21 | Pessimistic sync under a merge policy (atomic resolve-and-commit) | — | ◐ | Same as 20, and the policy-taking variant is not composed on the façade. |
| 22 | Repository administration (list / details / delete) | `client.projects` | ✅ | `run-gateway-contract.mjs` |
| 23 | Local-server adopt / reaper / orphan recovery | — | 🚫 | A browser cannot launch or adopt an OS process. Desktop-only by nature. |
| 24 | Directory / naming hierarchy within a project | `ws.dir()` → `WorkspaceDirectory` | ✅ | `WorkspaceDirectory` unit suite; example SPA threads it |
| 25 | History and workspace export / import bundles | — | ⬜ | A browser user cannot export their work or import a bundle. The route view marks this 🚫 n/a on the grounds that there is no filesystem; a browser has downloads and file pickers, so this is an absent capability rather than an inapplicable one. |
| 26 | Metamodel catalog (publish / fetch) | `client.metamodels` | ✅ | `run-gateway-contract.mjs` (publish, replace, per-nsURI isolation) |
| 27 | Multi-server workspace and session persistence | one server per `VellumClient`; session persistence | ◐ | Session persistence is present and documented. *Multi-server* is a deliberate simplification, not an omission — but a user with two Vellum servers has no single workspace across them. |
| 28 | Presence richness (per-element, character cursors, speculative shadow) | `PresenceSession` peers only | ⬜ | No `charCursor`, no `SpeculativeShadow` in any browser package. Browser presence is "who is here", not "where in the text, and what would their edit look like". |
| 29 | `previewUpdate` (dry-run — "what would this change?") | `ws.previewUpdate(policy)` | ✅ | façade suite; wired through host + façade with parity coverage |

## What this view catches that the route views do not

Five scenes are outright gaps — **7, 16, 17, 25, 28** — and each was verified as an absence across every browser
package (`vellum-*-web/src`, `vellum-example-spa*/src`), not inferred from a missing table row.

Two of them are invisible to a route view by construction:

- **Scene 25 (export / import bundles).** The `WorkspaceSdk` → browser mapping marks `export(Path)` /
  `importBundle(Path, …)` as **🚫 n/a**, reasoning from the Java signature: a browser has no `Path`. That is true
  of the *signature* and false of the *capability* — browsers download and pick files. Read as a route, the row is
  correctly closed; read as a scenario, a user cannot get their work out. A route view cannot see this, because
  the thing it is comparing against is the parameter type.
- **Scene 17 (attachment conflict).** Every verb it needs exists: attachments upload and download (scene 8, ✅),
  conflicts surface and resolve (scene 5, ✅). The scene is still undoable, because nothing composes them — there
  is no path from "two versions of one attachment differ" to a choice. This is the shape the user of a route view
  is least likely to notice, since every cell it would look at is green.

The ◐ rows are the other half of the point. Scenes 15, 19, 20 and 21 all have real browser APIs and no exercise
that drives the scenario, so they are exactly the class the verification map cannot speak to: it records whether
a *tier* runs, not whether a *feature* is demonstrated.

## What this document is not

It is not a roadmap, and the marks are not priorities — a 🚫 and a ⬜ can both be correct outcomes. It is not a
substitute for the route views, which answer a question this one cannot ("is this verb available?"). And the
status column is a judgement made by reading the code on the date of the last edit; only the scene enumeration is
mechanically kept in step with the tours.
