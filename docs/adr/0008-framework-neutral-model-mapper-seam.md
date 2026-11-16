# ADR 0008 — Framework-neutral model core and the model-mapper seam

- **Status:** Accepted — all four implementation phases built: the seam, its EMF adoption, the persisted
  per-project metamodel id, and the retired open-time prompt (see *Implementation phases*).
- **Date:** 2026-08-15
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0004](0004-offline-client-kit.md) (the neutral client-kit this seam lives in),
  [ADR 0005](0005-client-kit-emf-layer.md) (the opt-in EMF layer that becomes the seam's first implementation),
  [ADR 0001](0001-repository-module-split.md) (the `core` has no framework dependency; pluggable SPI seams),
  [vellum-rcp-emf-onboarding.md](../design/vellum-rcp-emf-onboarding.md) (the metamodel registry / reflective editor)

---

## Context

Vellum's core is already metamodel-agnostic. A project is a `Project` — a generic graph of identity-bearing
`ModelElement`s (a stable `ModelElementId`, a type **name**, datatype-valued attributes, and object-valued
references including containment and ordered many-valued features) — versioned as change packages of fine-grained
operations (`AttributeOperation`, `MultiAttributeOperation`+move, reference add/remove/move, containment,
create/delete, and the EMF-specific `FeatureMapOperation` / EMap ops). The core depends on no metamodeling
framework. **EMF is a strong affinity, not a dependency**: the operation vocabulary was designed to cover EMF's
structural features, but the universal part of it — attributes, references, containment, multiplicity, ordering,
identity, create/delete — is exactly the structural core of **EMOF** (the OMG MOF subset Ecore implements). The
feature-map and EMap operations are EMF luxuries other frameworks simply would not use.

Two concrete symptoms show that the framework boundary, though real, is **informal and under-specified**:

1. **The metamodel is supplied ad-hoc and never persisted.** Opening a historical version
   (`OpenVersionHandler`) or a model materializes the generic `Project` back into a typed model, which requires the
   metamodel — yet the server stores only type **names** on elements (`ModelElement.type()` is an EClass name, not
   a URI), so the workbench must **prompt for the metamodel namespace URI** every time. Nothing records *which*
   metamodel a project conforms to, forcing a prompt, and tempting a brittle name-based **inference** to avoid it.

2. **The mapping is a concrete class with no seam.** The projection between an EMF model and a `Project` lives in
   a concrete `EmfModelMapper` (`toProject` for share/commit, `toResource` for checkout/open) reached directly by
   the workbench. There is no interface a *different* framework could implement — so "could another metamodeling
   framework adapt to Vellum's operation-based change model?" has no place to plug in, even though the core is
   structurally ready for it.

The structural contract that makes a framework adaptable is well-defined (and gated by one requirement):
**stable, position-independent object identity**, plus a named type per object, named typed features
(attribute vs reference), containment as a distinguished reference kind, multiplicity + ordering, and an
identifiable metamodel. Frameworks that satisfy it natively (the MOF family — Ecore, UML/MOF, MPS, MetaEdit+) are
near drop-in; frameworks that key on position or name (raw ASTs, XML/JSON trees) need an identity layer first.

## Decision

Make the framework boundary explicit and close the metamodel-identity gap, without changing the core:

1. **Name the framework-neutral core, and define a mapper seam for it.** Introduce, in the neutral kit
   (`repository-clientkit`, package `clientkit.mapping`):
   - `ModelMapper<M>` — the bidirectional projection between a framework model `M` and the neutral `Project`
     (`toProject` = share/commit, `toModel` = checkout/open), plus `metamodelId()`. Its Javadoc states the
     six-point structural contract, with stable identity as the gating requirement.
   - `ModelMapperResolver` — resolves a `ModelMapper` from a persisted metamodel id (the framework-neutral
     "decoder ring" lookup).

   **EMF becomes the first implementation**: `EmfModelMapper` (+ the workbench's `MetamodelResolver` / metamodel
   registry) is adapted to satisfy the seam. The core and the kit stay framework-free; `M` is opaque to them.

2. **Persist a metamodel identifier with each project.** Record a framework-neutral metamodel id (EMF: the
   `EPackage` nsURI) at **share** time and carry it in the project's metadata (surfaced through
   `RemoteProjectDetails`), so it is known at every version. Checkout/open then **resolves the mapper from the
   stored id** — no prompt, no inference.

3. **Keep the core framework-neutral; frameworks plug in via the seam.** A new framework is never a core change:
   persist its schema id, register a `ModelMapper` for it, and ensure it supplies stable identity. The
   operation-based versioning, conflict detection, and merge are untouched.

The seam is drafted as part of this ADR (`clientkit.mapping.ModelMapper` / `ModelMapperResolver`); wiring
`EmfModelMapper` to it and persisting the id are the implementation phases below.

## Options considered

### A. Status quo — EMF-coupled mapper, ad-hoc metamodel

Keep the concrete `EmfModelMapper` and prompt for the nsURI. **Rejected**: it leaves the metamodel-identity gap
open (a prompt on every open), and there is no seam for another framework — the affinity stays an accident of the
implementation rather than a designed boundary.

### B. Infer the metamodel at open time (name matching)

Skip the prompt by matching the snapshot's type **names** against the registered metamodels. **Rejected as the
primary mechanism** (kept only as a legacy fallback): because only class *names* are stored, inference is
ambiguous whenever two metamodels share names, needs the root-vs-referenced-type distinction to avoid false
rejections, and a name match does not prove a feature match. It papers over the real gap — that the metamodel
identity is simply not recorded — instead of fixing it.

### C. Coarse projection seam + persisted metamodel id — **chosen**

A `ModelMapper<M>` with the two projection directions and a `metamodelId()`, plus a stored id per project. Matches
the existing mapper's real shape (`toProject` / `toResource` / nsURI), so EMF adapts with little churn; makes the
core's framework-neutrality explicit and testable; and removes the prompt by resolving the mapper from the stored
id. The structural contract lives in documentation and the round-trip law, where a coarse seam can enforce it by
test.

### D. Fine-grained structural reflection seam

Model the six-point contract as interfaces the framework's *elements* implement (identity, type, features,
containment, order). **Rejected**: it re-invents a MOF reflection API in the neutral kit and duplicates what
`ModelElement` already is. The coarse projection seam captures the same contract at the boundary with far less
surface, and the framework keeps using its own native element API on its side of `M`.

## Consequences

**Positive**
- The core's framework-neutrality becomes a **designed, documented boundary** rather than an implementation
  accident — "could framework X adapt?" reduces to "implement `ModelMapper<X>` and supply stable identity."
- The **metamodel-identity gap closes**: checkout/open resolves the mapper from the stored id, so the prompt (and
  the temptation to infer) disappears for any project shared after the change.
- The seam is **testable in the neutral kit**: the round-trip law (`toProject∘toModel` and `toModel∘toProject`)
  is a framework-agnostic conformance test every mapper must pass — the same TCK approach already used for the
  gateway seams.
- Non-EMF exploration (property graphs, RDF/TerminusDB, Datomic-style fact stores) gains a concrete entry point
  without touching core, and the EMF-specific ops (feature maps, EMaps) are cleanly optional.

**Costs / risks**
- A **storage/protocol change** to persist the metamodel id at share time and expose it via `RemoteProjectDetails`
  — the one non-additive part.
- **Existing projects carry no id.** They need a backfill or a default, with the prompt retained as the fallback
  for a project whose id is absent or unresolvable.
- An `EmfModelMapper` **refactor** to implement the seam (mechanical: its methods already match).
- The seam's generic `M` and the resolver wildcard add a little type ceremony at the neutral/framework boundary.

**Neutral / watch-items**
- **Stable identity is the gate.** For EMF it is the existing `ModelElementId` mapping; for a non-EMF framework
  without native identity, an identity-assignment layer is the first and hardest thing to build, and the seam
  cannot paper over its absence.
- The seam is deliberately coarse; per-element structural richness (option D) can be added later behind the same
  `metamodelId()` if a framework ever needs the core to reason structurally without materializing a model.

## Implementation phases

1. **Seam (this ADR):** `clientkit.mapping.ModelMapper` / `ModelMapperResolver` in the neutral kit. **Done.**
2. **Adopt for EMF:** `EmfModelMapping implements ModelMapper<XMIResource>` binds one metamodel and delegates to
   `EmfModelMapper` (`toProject` = share/commit, `toModel` = checkout/open, `metamodelId()` = nsURI), with a
   round-trip conformance test (`EmfModelMappingTest`). **Done.** (Wiring the workbench metamodel registry as a
   `ModelMapperResolver` folds into phase 4.)
3. **Persist the id:** a per-project metamodel id, stored on the `projects` table via `PersistenceProvider`
   (`setMetamodel`/`metamodel`), written at share (`RepositoryHttpClient.share(..., metamodelId)` →
   `POST /projects/{id}/share` with an optional `metamodel`) and read back via `GET /projects/{id}/metamodel`
   (`client.metamodelOf`) into `RemoteProjectDetails.metamodelId`. Legacy projects carry `null` → the caller falls
   back to prompting; no data migration needed. **Done.**
4. **Retire the prompt:** `OpenVersionHandler` resolves the metamodel from the project's persisted id
   (`WorkbenchSession.repositorySession().client().metamodelOf(projectId)`) and, when that id is registered, opens the
   historical version with no prompt; `OpenModelHandler` consults the same project-level id as a fallback after the
   model node's own recorded metamodel. The prompt survives only when the id is absent (a legacy project), the read is
   offline, or the metamodel is not registered in this workbench. **Done.**

## References

- Seam: `repository-clientkit/.../clientkit/mapping/ModelMapper.java`, `ModelMapperResolver.java`
- EMF implementation: `repository-clientkit-emf/.../EmfModelMapping.java` (+ `EmfModelMappingTest`), over
  `EmfModelMapper.java`; `repository-rcp/com.vellum.workbench.emf/.../MetamodelResolver.java`, `OpenVersionHandler.java`
- [ADR 0004](0004-offline-client-kit.md), [ADR 0005](0005-client-kit-emf-layer.md),
  [vellum-rcp-emf-onboarding.md](../design/vellum-rcp-emf-onboarding.md)
