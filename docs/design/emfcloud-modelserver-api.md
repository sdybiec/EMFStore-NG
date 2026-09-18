# Design note — Adapting the EMF.cloud Model Server REST API

**Status:** **assessment, nothing built.** A reading of the
[EMF.cloud Model Server](https://github.com/eclipse-emfcloud/emfcloud-modelserver) HTTP/WebSocket API against
Vellum's, to answer what adopting it would mean. The finding is that **three of its organising ideas collide
with decisions Vellum has already made and enforced**, and that the rest maps cleanly enough to be worth
taking. · **Scope:** the API shape and what it would cost here; not an implementation plan, not a
recommendation to build a façade. · **Related:** [tier-b-buildout.md](tier-b-buildout.md),
[tier-b-diagram.md](tier-b-diagram.md), [emfjson-binding-seam.md](emfjson-binding-seam.md),
[jsonschema-binding-seam.md](jsonschema-binding-seam.md),
[customizing-conflict-detection.md](customizing-conflict-detection.md); spec §3.2, §8.5, ADR 0008.
**Grounded in** `deploy/api/openapi.yaml`, `transport/http/server/RepositoryHttpServer.java`,
`editsession/ViewCommand.java`, `editsession/server/EditViewProtocol.java`,
`server/SoftConflictService.java`, `conflict/ReservationConflictDetector.java`, and the guards
`it/docs/{OpenApiCoverageTest,ClientRouteParityTest}.java`.

---

> The two APIs disagree about what a model **is**: a file you save, or a project with a version graph. Every
> collision below is that one disagreement, surfacing in a different endpoint.

## The two surfaces, side by side

Vellum addresses resources per concept — `/projects/{projectId}/` plus `checkout`, `checkoutVersion`,
`commit`, `head`, `changes`, `update`, `history`, `stateDigest`, `historyChain`, `canonicalForm`, `metamodel`,
`branches`, `events`, with `-stream` variants where a payload can be large.

The Model Server addresses **one** resource. Everything hangs off `/api/v2/models?modeluri=…`, with siblings for
`edit`, `save`, `saveall`, `undo`, `redo`, `validation`, `typeschema`, `uischema`, `modeluris`, `modelelement`,
`close` and `transaction`, and a WebSocket at `/subscribe?modeluri=…`.

## The three collisions

### 1. `modeluri` has nowhere to put a version

It names a model, usually a file path. Vellum's identity is **(project, branch, version)** over a real version
graph: `checkoutVersion` materializes a past state, `changes` spans two versions, `historyChain` walks them.
Adopting `modeluri` means encoding a tuple into a URI string and hoping every client agrees on the encoding.

This is the root collision and the other two are its consequences.

### 2. `save` is not `commit`, and `undo` is not Vellum's undo

`GET /save` persists a model to disk. A Vellum write is a **commit**: author, log message, parent version,
optimistic concurrency, a new version in the graph, and a 409 when the base moved. `save` carries none of those,
so a façade mapping commit onto it must invent an author and silently pick a parent.

`undo`/`redo` are server-side and per model. Vellum's undo is the **client's** pending list plus
`Canonization`, and its history is immutable by design. A server-side undo is only coherent against a Tier B
`EditSession` — a per-client hosted session — never against the repository.

Both are also **mutating GETs**, which Vellum's contract does not have and which caches and proxies are entitled
to mishandle.

### 3. `typeschema` / `uischema` would break ADR 0008

They derive JSON Schema and UI schema from the Ecore, which requires **the server to parse metamodels**. Vellum
stores metamodels as opaque `.ecore` bytes precisely so that only `repository-clientkit-emf` depends on EMF, and
that is no longer a convention — `ModuleBoundaryTest.onlyTheEmfClientKitDependsOnEmf` fails the build on an EMF
dependency outside the declared EMF-facing packages.

**There is a way out, and this codebase has already used it twice.** The containment policy is derived on the
client and *published at share time*; the metamodel id and content-type ride the same payload. A schema is the
same shape of problem and takes the same answer: derive where EMF already is, publish the result, leave the
server storing bytes.

## Where it maps cleanly

| Model Server | Vellum | Note |
| --- | --- | --- |
| v2 "patch" edits | `ViewCommand` | the concept already exists — see below on addressing |
| `POST /transaction`, WS `execute`/`close`/`roll-back` | `beginGroup`/`endGroup`, `TransactionalChangeRecorder` | one net composite per committed transaction |
| `GET /validation`, `/validation/constraints` | `SoftConflictService.checkProjectHeads` | violations per branch head, advisory — the closest match in the whole API |
| `ws /subscribe` | `/projects/{id}/events` (SSE) + Tier B `SessionEvent` | compatible shape, different philosophy |

**The addressing difference inside "patch" is the one to keep.** The Model Server offers JSON Pointer paths
(`/workflows/0/name`) as well as EMF fragment URIs (`modeluri#objectID/featureName`). Path addressing **breaks
under concurrency**: `/workflows/0` names a different element the moment someone inserts at index 0, and
Vellum's entire conflict model — reservations, move-vs-move grading, containment checks — is keyed on element
ids. The fragment-URI format is the compatible one; the JSON Pointer format is not, and accepting it would mean
resolving a path to an id at a moment that may already be stale.

**Subscriptions differ in kind, not shape.** The Model Server pushes *content*; Vellum pushes a *hint* and the
client pulls. That is deliberate and documented, and a façade would have to either pull-then-push on the
client's behalf or change the contract.

## Three options

**A — a compatibility façade.** A separate binding speaking Model Server v2 over Vellum. The value is real:
existing EMF.cloud, GLSP and Theia clients run unmodified. The cost is that the version dimension has nowhere to
live and `save` lies. If this is taken, the façade should **pin one branch at head and say so**, converting the
lie into a documented restriction.

**B — adopt the shapes that fit.** `/validation`, the transaction endpoints, and the subscription options;
leave `modeluri`, `save`, `undo`/`redo` and the schema endpoints. No false compatibility claim, and nothing to
undo later.

**C — full adoption.** Rejected. It requires server-side EMF, mutating GETs, and a persistence model Vellum does
not have.

**The recommendation is B**, with A reached for only when a concrete client has to run unmodified — that is a
product decision, not an architectural one, and it should be made against a named client rather than in general.

## What it costs here, which is not nothing

Routes are guarded in both directions. `OpenApiCoverageTest` requires every dispatched route to be in
`deploy/api/openapi.yaml` **and** every contract route to actually be served. `ClientRouteParityTest` requires
every server route to be reached by a client or carry a recorded, still-valid explanation. A façade is
effectively a **third transport**, and those guards will want it covered the way HTTP and Hessian are.

If any of it lands as an endpoint interface, `ProjectManagementEndpoint`'s contract applies — no overloads, no
`default` methods — and that is now enforced by
`ModuleBoundaryTest.theProjectManagementEndpointObeysTheWireConstraintsItsContractNames`.

## What this note cannot say

The Model Server surface above was read from **the project's own documentation**, not from its source, and not
from a running instance. Endpoint names, the v1/v2 split and the three patch formats are reported as documented;
nothing here has been exercised against a live server. Every claim about *Vellum's* side is checkable in this
tree, and every claim about *theirs* is checkable only against a snapshot of their README. That asymmetry is the
reason this is an assessment rather than a plan, and anyone acting on it should re-read their API first.
