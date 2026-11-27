# ADR 0014 — A metamodel-neutral model content-type and the `ContentTypeHandler` seam

- **Status:** Accepted — implemented, all phases. Share and checkout are fully content-type-driven and family-neutral;
  the phase 6 follow-ons (Cambium upgrade-on-checkout, schema-derived editor selection, a JSON-family handler) are
  built. Two honest limits, stated in phase 6: no non-EMF **editor** ships yet, so the schema-derived route is
  exercised but not yet load-bearing for a user; and the JSON handler is additive to `MetamodelBinding`, not a
  replacement for it
- **Date:** 2026-08-22
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0008](0008-framework-neutral-model-mapper-seam.md) (persist a metamodel id per project — the
  record this generalizes), [ADR 0004](0004-offline-client-kit.md) (the server stores schema data as opaque bytes
  and never parses it), [ADR 0009](0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md) and
  [ADR 0012](0012-emfjson-shape-and-rubric-json-metamodel.md) (the EMF-free metamodel families this must serve),
  [ADR 0011](0011-headless-vellum-sdk.md) (the headless SDK where "no EMF layer" is the common case),
  [vellum-rcp-model-repositories-vs-emfstore.md](../design/vellum-rcp-model-repositories-vs-emfstore.md) §9.7–9.9
  (metamodel distribution — B(i)/B(ii)/B(iii))

---

## Context

ADR 0008 closed the metamodel-identity gap for EMF by persisting a per-project **metamodel id** — the `EPackage`
nsURI — at share, and resolving the mapper from it at checkout/open. The whole distribution mechanism
(`MetamodelDistribution`, the catalog and per-project `.ecore` attachment) hangs off that one string. Two things
about it are **EMF-shaped**, and now bind:

1. **The identity string is an nsURI.** `ProjectMetamodel.idOf` derives it from each model's
   `Structure.METAMODEL_NS_URI`; `RepositoryHttpClient.share(…, metamodelId)` persists it; the catalog is keyed by
   it (`putCatalogMetamodel(nsUri, …)`). For an EMF-free family there is no nsURI, so the metamodel-neutral kit has
   an EMF-flavoured hole in it.

2. **"No metamodel" is a special case, not a modelled one.** The seam that fetches-and-registers a metamodel is
   `MetamodelDistribution` (bound to `WorkbenchMetamodelDistribution` at start-up); when it is **unbound** — headless
   (ADR 0011), or an EMF-free family (JSON-LD / Rubric, ADR 0009/0012) — the fetch-and-register step is simply
   **skipped**. That "skip when unbound" is the framework leaking through a hole shaped like its own absence.

Meanwhile the EMF-free families genuinely need *some* association. A `Rubric` model conforms to a Rubric grammar; a
plain emfjson model conforms to nothing downloadable but still has a *kind*. And **Cambium** — versionable,
upgradable EMF models — needs more than an nsURI: the upgrade pipeline must know the **package and version** a
stored model was written at to plan an upgrade to a newer one. A single stable nsURI cannot carry a version that
changes as the model is upgraded.

The proposal: store a **metamodel-neutral content-type string** with every model. For EMF it *is* the nsURI; for
Cambium it additionally encodes package + version; for other families it is whatever that family needs to translate
its model kinds and versions to/from a string. The server keeps storing an opaque string (ADR 0004/0008 invariant
intact) — the generalization is entirely client-side.

> **Naming hazard — two "content types".** The RCP already has a *content type*: `ModelEditorSelector` picks an
> editor from Eclipse `org.eclipse.core.runtime.content.IContentType` ids (`ModelEditorOpener` derives them by
> probing the model). That is **editor routing**, a different axis from **schema identity**. This ADR's type lives in
> `clientkit.mapping` and is never an Eclipse `IContentType`. The two must not be conflated in code or prose; the RCP
> editor-selection content type stays as-is and may, at most, be *derived from* the schema content-type by a handler.

## Decision

Introduce a metamodel-neutral **content-type** as the model's schema identity, and generalize the two EMF-specific
seams into one **`ContentTypeHandler`** registry keyed by scheme. Concretely:

1. **A structured, client-parsed, server-opaque content-type.** A value type in `clientkit.mapping`:

   ```java
   // repository-clientkit  ·  package clientkit.mapping
   //
   // A metamodel-neutral identity for a stored model's schema. Server-opaque: stored and compared as a
   // string (via format()), parsed ONLY by handlers on the client. This is NOT
   // org.eclipse.core.runtime.content.IContentType (the RCP editor-routing content type; see ModelEditorSelector).
   //
   //   format:  scheme ':' identifier ( ';' key '=' value )*
   //   emf:      "emf:http://example/library/1.0"
   //   cambium:  "cambium:http://example/library/1.0; pkg=com.acme.library; v=2.43; upgrades=true"
   //   rubric:   "rubric:acme/order; v=3"
   public record ContentType(String scheme, String identifier, Map<String, String> params) {
       public String format();                        // canonical string (stable key ordering)
       public static ContentType parse(String s);     // inverse; a bare nsURI parses as scheme "emf" (legacy)
       public Optional<String> param(String key);
   }
   ```

   The `scheme` selects the handler; `identifier` is the family's primary id (EMF: the nsURI); `params` are
   family-private (Cambium's `pkg`/`v`). The server sees only `format()`.

2. **One dispatch seam, replacing the EMF-specific pair.** `ContentTypeHandler` subsumes both
   `MetamodelDistribution.Access` (isRegistered / metamodelFor / register) and the EMF `MetamodelResolver`:

   ```java
   // repository-clientkit  ·  package clientkit.mapping
   public interface ContentTypeHandler {
       String scheme();                                   // the ContentType.scheme() this handler owns

       // Can models of this content-type be interpreted in this process right now?
       // (EMF: the metamodel is registered; a no-backing family: always true.)
       boolean isResolvable(ContentType ct);

       // The schema bytes to publish at share so a client that lacks it can fetch it, or empty when the
       // family has no downloadable backing artifact (plain JSON kinds → nothing to distribute).
       Optional<byte[]> backingArtifact(ContentType ct);

       // Stable, content-addressable dedup key for the distribution catalog — NOT the raw content-type
       // (Cambium's version would fragment the catalog). EMF: the nsURI. Cambium: nsURI + "@" + version.
       String distributionKey(ContentType ct);

       // Load a fetched artifact into this process and persist it, so isResolvable(ct) becomes true.
       void register(ContentType ct, byte[] artifact);
   }
   ```

   A tiny registry binds one handler per scheme at start-up (the same inversion `MetamodelDistribution.bind` uses,
   so the `ui` bundle need not see the EMF layer):

   ```java
   public final class ContentTypes {
       public static void bind(ContentTypeHandler handler);              // idempotent, keyed by scheme()
       public static Optional<ContentTypeHandler> handlerFor(ContentType ct);

       // checkout: resolve locally, else fetch the backing artifact (catalog B(ii) → per-project B(i)) and register.
       // No handler, or a handler that already isResolvable, or one with no backingArtifact ⇒ nothing to fetch.
       public static void ensureResolvable(ContentType ct, RepositoryGateway gateway, String projectId);

       // share: publish the backing artifact (if any) under the handler's distributionKey.
       public static void publish(ContentType ct, RepositoryGateway gateway, String projectId);
   }
   ```

   The "skip when unbound" special case disappears: it becomes **"no handler, or nothing to distribute"** — a
   modelled, principled no-op rather than a hole shaped like EMF's absence.

3. **Store the content-type per model, versioned; keep a derived project-level pointer.** Generalize the node
   attribute `Structure.METAMODEL_NS_URI` → `Structure.CONTENT_TYPE` (dual-written during the transition), stamped
   by the mapper at share/import and travelling with the structure — so **every committed version records the
   content-type it was written at** (this is what Cambium's upgrade pipeline reads). `ProjectMetamodel.idOf`
   generalizes to `contentTypesOf(project)`; the persisted per-project field (`setMetamodel`/`metamodelOf`) becomes
   a derived **cache of the head's content-type(s)** for the checkout-time fetch decision, not the authority.

4. **Keep the server opaque; keep EMF behaviour byte-for-byte.** The wire gains a `contentType` field additively
   next to `metamodel`; the server stores and gates it exactly as today. The **EMF handler wraps the existing
   `WorkbenchMetamodelDistribution`/`MetamodelResolver` verbatim** (`isResolvable` = `registry.resolve(nsUri)` is
   present, `backingArtifact` = `toEcoreBundle`, `register` = `fromEcore` + persist, `distributionKey` = nsURI), so
   an EMF project checks out identically. Cambium is the EMF handler plus version-aware `distributionKey` and
   upgrade metadata; the JSON families bind a **no-backing** handler.

## Options considered

### A. Opaque scalar content-type

One string, family owns the entire encoding, server stores it verbatim. Simplest — a near-rename of the ADR 0008
id. **Rejected as the primary shape:** every consumer that needs a *field* (Cambium's version, package) re-parses
ad hoc, families share no grammar and drift, and there is no place to hang the catalog dedup rule (a version-bearing
scalar would fragment the content-addressed catalog).

### B. Structured, media-type-shaped, client-parsed — **chosen**

`scheme : identifier ; params`, parsed only by handlers, opaque to the server. Carries Cambium's package/version
without teaching the server anything, gives every family a shared grammar, and gives the catalog a clean
handler-extracted dedup key. Costs a small kit codec (`ContentType.parse/format`) and a handler per family — both
mirror seams the kit already has (`MetamodelDistribution`, `ModelMapperResolver`).

### C. Typed record on the wire (JSON/CBOR `{scheme, id, version, params}`)

Most expressive. **Rejected:** a structured *wire* payload invites the **server** to parse it, eroding the
opaque-store invariant (ADR 0004/0008) that is the whole reason distribution is safe. Option B keeps the structure
strictly client-side; the wire stays a string.

### Storage axis — per-project mutable field vs. per-model versioned attribute

ADR 0008 stores one mutable metamodel id per project. That is correct only while the identity is **stable forever**
(a bare nsURI). Cambium's version is *part of* the identity and changes on upgrade, so the authority must be the
**per-model, per-version** attribute (chosen); the per-project field is kept as a derived head-cache. Making the
project field authoritative (option: bump it on every upgrade commit) was **rejected** — it loses the per-version
history the upgrade pipeline needs and can't represent a heterogeneous project.

### Naming — "content-type" vs. a fresh term

The concept could be named to avoid the Eclipse `IContentType` clash (e.g. `SchemaCoordinate`, `ModelType`). We
**keep "content-type"** (the requesting term, and the right HTTP/media-type intuition) but isolate it: the Java type
is `clientkit.mapping.ContentType`, never an Eclipse `IContentType`, and the doc/code call the editor-routing one
"editor content type" wherever both appear. If review finds the collision too costly, `SchemaCoordinate` is the
fallback rename — the seam is unaffected.

## Consequences

**Positive**
- **The EMF-free hole closes as a modelled case.** "Seam unbound → skip" becomes "no handler / no backing
  artifact" — headless (ADR 0011) and JSON families (ADR 0009/0012) stop being exceptions.
- **Cambium gets its upgrade coordinates for free**, carried in the identity string and recorded per version, with
  the server none the wiser.
- **Heterogeneous projects become representable** — per-model content-types don't assume one schema per project the
  way the single project-level id does.
- **EMF is unchanged** — the handler wraps today's distribution code; existing projects and the whole §9.7–9.9
  mechanism keep working.
- Still **server-opaque and TCK-testable**: the handler contract (resolve/publish/register round-trip) is a
  neutral-kit conformance test in the same style as the mapper and gateway seams.

**Costs / risks**
- **Additive wire + storage change** (`contentType` beside `metamodel`), and a mapper/attribute generalization
  (`METAMODEL_NS_URI` → `CONTENT_TYPE`), dual-written through a transition.
- **A parser is new surface.** `ContentType.parse/format` must be total and stable (canonical param ordering) so the
  string compares equal across peers; fuzz/round-trip it.
- **Catalog dedup depends on `distributionKey` discipline** — a handler that returns the raw content-type (version
  and all) silently fragments the content-addressed catalog. This is a handler-author footgun to document and test.
- **Two "content types" in the tree** (schema vs. editor routing) — a permanent readability tax the naming rule
  above must hold the line on.

**Neutral / watch-items**
- **Back-compat is a handler, not a migration.** The EMF handler parses a bare legacy nsURI as `emf:<nsURI>`, so
  existing record-A attributes and `metamodelOf` values just work; no data migration. Dual-write the new attribute
  for one release, then read-through.
- **Server-side listing stays coarse.** If we ever want "list projects by family", expose only the opaque `scheme`
  prefix for partitioning — never let the server parse params.
- This supersedes the EMF-specific framing of ADR 0008's persisted id (it becomes one scheme among several); ADR
  0008's mapper seam (`ModelMapper`/`ModelMapperResolver`) is orthogonal and unchanged — a `ContentType` resolves a
  handler *and* selects the `ModelMapper`.

### Amendment: the stamp reached one family, because nothing asked the others

Phase 3a below says the content-type is "dual-written with `METAMODEL_NS_URI` **by `EmfModelMapper`**", and that is
exactly what shipped: the two attributes were written in two places, both inside that one class. The bullet above
called the mapper seam "orthogonal and unchanged", and that was the mistake — the seam is where a family says what
its models are, so leaving it unchanged left the declaration in one family's implementation.

The consequence was not a wrong label. A JSON-LD or Rubric project has no reserved-structure model node to stamp
(its mapper synthesizes a containment root, not a Vellum directory), so such a project recorded **neither** a
content-type nor a metamodel id. Share therefore published no metamodel and checkout resolved no binding: the whole
distribution path was inert for every family but EMF. Nothing failed — it did nothing, which is why it lasted.

Closed by making the declaration part of the seam. `ModelMapper.contentType()` is **abstract**: every default is a
way to be wrong quietly (deriving one from `metamodelId()` labels every family `emf:`, which is `parse`'s correct
reading of *legacy* data and the wrong guess for a family that never declared itself), so the compiler asks instead.
`ProjectMetamodel.stamp` is the one primitive that writes both attributes, since it is one fact written twice and
the pair had already drifted into a family's own code. `WorkspaceActions.shareLocal` takes a declared `ContentType`
for a project that carries no stamp, which is the honest answer for a flat-graph family. `MetamodelBindingContract`
now asserts that a family's scheme is its own — specifically that the EMF scheme belongs to the EMF family and to no
other, since answering with it is indistinguishable from never having declared anything.

## Implementation phases

1. **Seam.** `clientkit.mapping.ContentType`, `ContentTypeHandler`, `ContentTypes` registry, with a round-trip/format
   conformance test. No behaviour change. **Done** (`ae967f4`).
2. **EMF handler.** `EmfContentTypeHandler` (`scheme = "emf"`, `distributionKey = nsURI`, legacy bare-nsURI parsing)
   over a `MetamodelRegistry` + `EmfMetamodels`; the single register loop extracted to `EmfMetamodels.registerBundle`
   and shared with `WorkbenchMetamodelDistribution`, whose behaviour is proven unchanged through the seam
   (`MetamodelDistributionLive*`). **Done** (`8bbf800`).
3. **Persist the content-type.** (3a) `Structure.CONTENT_TYPE` on the model node, dual-written with
   `METAMODEL_NS_URI` by `EmfModelMapper`; `ProjectMetamodel.contentTypesOf` / `contentTypeOf` — the authoritative,
   versioned record A, which already travels in the structure resource. **Done** (`1a584ce`). (3b) the per-project
   `contentType` wire/server cache (record B) beside `metamodel` — `PersistenceProvider` (+ InMemory/Jdbc/Caching/
   FaultInjecting), `RepositoryService`/`Secured` share overloads + READ-gated getter, the `share` body +
   `GET /projects/{id}/contentType`, `RepositoryHttpClient`, `RemoteProjectDetails.contentType`,
   `HttpRepositoryGateway.details`, `WorkspaceActions.shareLocal`; pinned across both bindings in the
   `RepositoryGatewayContract` TCK. **Done** (`62980f4`).
4. **Checkout flow cut-over.** `MetamodelStartup` binds the EMF handler into `ContentTypes`;
   `WorkspaceActions.ensureMetamodel` is content-type-first (dispatch via `ContentTypes.handlerFor`, fetch by the
   handler's `distributionKey`, register through the handler), with the ADR 0008 metamodel-id path as the fallback for
   a project/server with no content-type or when no handler is bound. EMF checkout is byte-for-byte unchanged;
   verified end to end headless (`EnsureMetamodelContentTypeOverHttpTest`) and against the RCP live tests. **Done**
   (`f474f20`).
5. **Publish cut-over + family-neutral proof.** `WorkspaceActions.publishMetamodel` is content-type-first (symmetric
   to phase 4's checkout): the family handler produces the backing artifact, published under its own
   `distributionKey` (EMF: the nsURI, so the catalog still dedups by identity); a handler with no backing artifact
   publishes nothing. Metamodel-id fallback preserved. Proven family-neutral end to end by a non-EMF, no-backing
   handler routed through checkout (`NonEmfContentTypeCheckoutOverHttpTest`) — the EMF-free "skip becomes a modelled
   no-op". **Done** (`6f57dce`). With this, the share and checkout flows are fully content-type-driven and no longer
   EMF-shaped.
6. **Follow-on features the seam now enables** (named initiatives, not mechanical cut-overs). **Done** (`c77bf8b`).

   The three arrived together because they interlock: the version axis needed two new seam members, the editor axis
   needed one, and the moment a second and third handler existed the seam became multiply-implemented — so
   `ContentTypeHandlerContract` (and the five-defect `ContentTypeHandlerContractDriftTest` that gives it its
   authority) is part of the same work rather than a follow-up to it. The three new members are all `default` and all
   empty/refusing by default, so a handler that wants none of this needs no code to say so.

   - **Cambium upgrade-on-checkout.** `CambiumContentTypeHandler` (`scheme = "cambium"`, `distributionKey = nsURI@v`,
     the version in the `v` parameter and the nsURI stable in the identifier) resolves *and* drives `ModelUpgrader`
     through `CambiumMigrationStrategy`. The new neutral pair is `ContentTypeHandler.upgradeTarget` /`upgrade`, and it
     exists because the case Cambium is built for cannot be said with resolve/fetch/register alone: a model one
     version behind is **resolvable** — this process holds a metamodel it can translate from — and still needs
     translating. Three properties are load-bearing and tested: the upgrade runs **one way** (a model from the future
     is *un*resolvable, so it is fetched, never downgraded); `upgrade` is a **function** and `ProjectMetamodel.restamp`
     is a separate step, so a project is never re-labelled as a version it was not translated to; and
     `upgradeOnCheckout` **propagates** a failed upgrade while still swallowing a missing content-type, which is the
     one place it deliberately differs from `ensureMetamodel`'s best-effort posture.
     (`CambiumUpgradeOnCheckoutOverHttpTest`, `CambiumContentTypeHandlerConformanceTest`.)
   - **Schema-derived editor selection.** The redesign this ADR hedged about turned out to need no redesign. The
     Eclipse `IContentType` axis stays exactly as it is, and `ContentTypeHandler.editorContentTypeIds` lets the family
     that owns the schema *contribute* ids to the front of the most-specific-first list `ModelEditorSelector` already
     consumes — the one direction the naming rule above permits (editor derived from schema, never the reverse).
     `OpenModelHandler` reads the node's `CONTENT_TYPE` stamp and passes it; EMF's handler contributes nothing,
     because the content types declared for an EMF model's namespace already route it, and that non-change is
     asserted against the live platform registry rather than argued (`SchemaDerivedEditorRoutingTest`). Until
     2026-11-27 this sentence said a synthetic-XMI probe routed it "correctly"; the probe also returned content types
     it could not rule out, and in the workbench, which ships the sample editor, routed every dynamic metamodel's
     model to the Extended Library editor. Selection now
     reads which content types declare the namespace (`vellum-rcp-emf-onboarding.md` §4.1).
     **What is still true of the original hedge:** this pays off with a non-EMF editor family in play, and no such
     editor ships. The mechanism is proven end to end against a registered content type; the JSON editor that would
     make it matter to a user is an editor, not a seam, and is not built here.
   - **A non-EMF handler for the JSON families.** `JsonLdContentTypeHandler` serves both ADR 0009/0012 shapes under
     one scheme — a plain `@context` and a Rubric-described document — because the scheme says what the content *is*
     and the identifier is what resolves the schema, which is the split `JsonLdModelMapping.contentType()` already
     recorded. `isResolvable` is unconditionally `true`, and that is the honest answer rather than a shortcut: a
     JSON-LD graph is read by the neutral substrate with or without a schema, which is exactly the no-backing family
     this ADR modelled. A held Rubric is still published at share under its id and installed on a peer by `register`,
     with one refusal — a Rubric whose declared id disagrees with the key it was fetched under, because a catalog that
     serves one grammar under another's key has no other symptom.
     **The consolidation is deliberate and partial**, as this ADR warned: the richer capabilities (conflict policy,
     containment, validation) keep riding `MetamodelBinding`, resolved on demand by `WorkspaceActions.bindingFor`.
     Moving them onto a five-method interface with no place for four of them would be a demotion, not a
     consolidation, so the handler is additive and the `MetamodelBinding` path is unchanged.

## References

- Generalizes: `repository-clientkit/.../clientkit/mapping/MetamodelDistribution.java`,
  `.../mapping/ProjectMetamodel.java`; `repository-clientkit-emf/.../MetamodelResolver.java`,
  `repository-rcp/com.vellum.workbench.emf/.../WorkbenchMetamodelDistribution.java`
- Storage/flows touched: `repository-client/.../workspace/directory/Structure.java` (`METAMODEL_NS_URI` →
  `CONTENT_TYPE`); `RepositoryService.share` / `PersistenceProvider.setMetamodel` / `RepositoryHttpClient.share` /
  `metamodelOf`; `Checkouts.ensureMetamodel`; `EmfModelMapper.toStructuredProject`
- Phase 6: `repository-emf/.../cambium/CambiumContentTypeHandler.java`,
  `repository-clientkit-jsonld/.../jsonld/JsonLdContentTypeHandler.java`,
  `WorkspaceActions.upgradeOnCheckout` / `editorContentTypeIds`, `ProjectMetamodel.restamp`,
  `ModelEditorOpener.editorContentTypeIds`; conformance in
  `repository-clientkit-testkit/.../testkit/ContentTypeHandlerContract.java` (+ `…ContractDriftTest`)
- Naming boundary: `repository-clientkit/.../clientkit/editor/ModelEditorSelector.java` (the *editor* content type,
  distinct from this one)
- [ADR 0008](0008-framework-neutral-model-mapper-seam.md), [ADR 0004](0004-offline-client-kit.md),
  [ADR 0009](0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md),
  [ADR 0012](0012-emfjson-shape-and-rubric-json-metamodel.md), [ADR 0011](0011-headless-vellum-sdk.md),
  [vellum-rcp-model-repositories-vs-emfstore.md](../design/vellum-rcp-model-repositories-vs-emfstore.md) §9.7–9.9
