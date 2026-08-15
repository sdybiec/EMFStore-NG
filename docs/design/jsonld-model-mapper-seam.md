# Design sketch — `ModelMapper<JsonLdDocument>` (the JSON-LD mapper)

- **Status:** Implemented in `repository-clientkit-jsonld` (`JsonLdDocument`, `JsonLdModelMapping` + round-trip
  `JsonLdModelMappingTest`). The concrete model differs slightly from the sketch below — a node carries a single
  nullable `@type`, and containment is tracked per node (an owner) rather than per feature, so a predicate may mix
  embedded and referenced children. Literals are single- or many-valued (a many-valued literal maps to a many-valued
  attribute, `@list`-ordered or set per adaptation #1) and carry an optional `@type`/`@language` tag (encoded into one
  codec-safe scalar under `@vellum:lit:`). A predicate may mix literals and node values — the literals go to the
  many-valued attribute, the nodes to the reference list, and a recorded value-order shape (`@vellum:shape:…`)
  round-trips the interleaving. Blank nodes (`_:b0`) are skolemized to a deterministic, reversible Skolem URN
  (`urn:vellum:genid:b0`) so they have durable identity in the graph and round-trip. No mapper-level scope gaps remain;
  matching blank nodes across a fresh re-import stays inherently impossible (the anonymous-identity gap).
  **JSON-text expansion** is now provided too by `JsonLdExpander` (built on the transport's dependency-free `Json`
  parser — no external library): it applies the `@context` (inline or string, `@vocab`/`@base`/default-`@language`,
  prefixes, per-term `@id`/`@type`/`@container`/`@language`) and expands `@graph`, `@list`, refs, embedded nodes,
  tagged literals, and unlabeled (blank) nodes. Full-JSON-LD features (remote/scoped contexts, named graphs,
  `@reverse`/`@nest`/`@index`, multiple `@type`s) are the documented out-of-scope set, for which an upstream full
  processor's expanded output maps directly.
- **Related:** [ADR 0009](../adr/0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md) (phase 2 — "the intended
  second, non-EMF `ModelMapper`"), [ADR 0008](../adr/0008-framework-neutral-model-mapper-seam.md) (the seam and the
  six-point structural contract this implements)

This sketches the JSON-LD implementation of the ADR 0008
[`ModelMapper<M>`](../../repository-clientkit/src/main/java/com/humanfactor/emf/repository/clientkit/mapping/ModelMapper.java)
seam — the proof that the seam is genuinely framework-neutral, not EMF-in-disguise. It mirrors the EMF implementation
([`EmfModelMapping`](../../repository-clientkit-emf/src/main/java/com/humanfactor/emf/repository/clientkit/emf/EmfModelMapping.java))
and would live in a new opt-in module `repository-clientkit-jsonld` (sibling of `repository-clientkit-emf`), package
`com.humanfactor.emf.repository.clientkit.jsonld`. The core and neutral kit stay JSON-free; `JsonLdDocument` is the
opaque `M`.

## Why JSON-LD clears the six-point contract (the whole reason it's the second target)

JSON-LD is a serialization of RDF, which is **identity-first** — and identity is the gate. Each contract point maps to
a JSON-LD construct read *from the data*, not imposed by convention:

| Contract point (ADR 0008) | JSON-LD construct | Note |
|---|---|---|
| **Stable identity** (the gate) | node **`@id`** (an IRI) → `ModelElementId` | ✅ native for IRI nodes; blank nodes (`_:b0`) are the caveat (below). |
| Named type | **`@type`** (an IRI) → element type name | The type name Vellum stores; resolved against the metamodel on `toModel`. |
| Attribute vs reference | a literal `{"@value": …}` → attribute; a `{"@id": …}` node → reference | Read from the value shape. |
| Containment | an **embedded node** (has its own predicates) → contained child; a bare `{"@id": …}` → cross-reference | The reference/containment split is explicit in the nesting. |
| Multiplicity + ordering | `@list` → **ordered** many-valued; plain / `@set` → **unordered** many-valued | RDF is set-by-default (adaptation #1). |
| Identifiable metamodel | the **`@context`** IRI (or governing ontology / SHACL shape IRI) → `metamodelId()` | A URI, exactly like EMF's nsURI. |

Two adaptations are genuine design, not free (both from ADR 0009), and both appear in the sketch below: **default
many-valued features to unordered**, and **synthesize a containment spine** because RDF is a flat graph with no single
tree.

## The framework model — `JsonLdDocument` (the opaque `M`)

`M` is a parsed JSON-LD document in **expanded/nested** form (the form that preserves embedding, so containment is
readable). It is the JSON-LD analogue of EMF's `XMIResource`. Kept behind a thin shape so the mapper reads cleanly and
does not bind a specific JSON library (Titanium JSON-LD, Jackson, …) into the sketch.

```java
package com.humanfactor.emf.repository.clientkit.jsonld;

import java.util.List;

/** A parsed JSON-LD document in expanded/nested form — the framework model the mapper projects (the opaque {@code M}). */
public interface JsonLdDocument {

    /** The canonical schema id: the {@code @context} IRI, or the governing ontology / SHACL shape IRI. */
    String contextId();

    /** The document's top-level node objects (the roots of the embedding tree). */
    List<JsonLdNode> roots();

    /** One node object: an {@code @id}, zero or more {@code @type}s, and predicate → values. */
    interface JsonLdNode {
        String id();                 // the node @id (an IRI, or a blank-node id "_:bN")
        List<String> types();        // @type IRIs (RDF allows several; the mapper takes the first as the type name)
        List<Property> properties(); // predicate → its value(s)
    }

    /** One predicate and its values; {@code ordered} distinguishes an {@code @list} from a plain set. */
    record Property(String predicate, boolean ordered, List<Value> values) {}

    /** A predicate value: a literal, a bare reference, or an embedded child node. */
    sealed interface Value permits Literal, Ref, Embedded {}
    record Literal(Object value, String datatype, String language) implements Value {} // {"@value":…,"@type":…,"@language":…}
    record Ref(String id) implements Value {}                                          // {"@id":…} — a cross-reference
    record Embedded(JsonLdNode node) implements Value {}                               // a nested node — containment
}
```

## The mapper — `JsonLdModelMapping implements ModelMapper<JsonLdDocument>`

Mirrors `EmfModelMapping`: bind one schema, project to and from `Project`, and expose the schema id Vellum persists.

```java
package com.humanfactor.emf.repository.clientkit.jsonld;

import com.humanfactor.emf.repository.clientkit.mapping.ModelMapper;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import java.util.Objects;

/**
 * The JSON-LD implementation of the framework-neutral {@link ModelMapper} seam (ADR 0008/0009): projects a
 * {@link JsonLdDocument} to and from the repository's {@link Project}. {@link #metamodelId()} is the document's
 * {@code @context} IRI — the id Vellum persists so checkout/open resolves this mapper without prompting.
 *
 * <p>Identity comes from {@code @id} (an IRI → a stable {@link ModelElementId}); type from {@code @type}; the
 * reference/containment split from the value shape ({@code @id} ref vs embedded node); ordering from {@code @list}.
 * Because RDF is a flat graph, {@link #toProject} synthesizes a single containment root (below).
 */
public final class JsonLdModelMapping implements ModelMapper<JsonLdDocument> {

    /** The synthetic containment spine: a well-known root that owns every otherwise-uncontained node (adaptation #2). */
    static final ModelElementId DOCUMENT_ROOT = ModelElementId.fromString("jsonld:document-root");
    static final String DOCUMENT_TYPE = "jsonld:Document";
    static final String CONTAINS = "jsonld:contains"; // the root's containment feature; a spine artifact, not real data

    private final String contextId;

    public JsonLdModelMapping(String contextId) {
        this.contextId = Objects.requireNonNull(contextId, "contextId");
    }

    @Override
    public String metamodelId() {
        return contextId;
    }

    @Override
    public Project toProject(JsonLdDocument model) {
        InMemoryProject project = new InMemoryProject();
        ModelElement root = ModelElement.create(DOCUMENT_ROOT, DOCUMENT_TYPE);
        project.addElement(root);
        for (JsonLdDocument.JsonLdNode node : model.roots()) {
            ModelElementId childId = writeNode(project, node);   // recurse: embedded nodes become contained children
            root.references(CONTAINS).add(childId);              // spine: the root contains each top-level node
        }
        return project;
    }

    @Override
    public JsonLdDocument toModel(Project project) {
        // Read from DOCUMENT_ROOT's CONTAINS list; each contained element becomes a document root node (the synthetic
        // root itself is dropped — it is a spine artifact). Types are resolved as @type IRIs against this schema; a
        // type/predicate the schema does not define is a metamodel mismatch and throws, per the ModelMapper contract.
        throw new UnsupportedOperationException("sketch");
    }

    /** Map one node: @id → id, @type → type name, literals → attributes, refs → references, embedded → containment. */
    private ModelElementId writeNode(InMemoryProject project, JsonLdDocument.JsonLdNode node) {
        ModelElementId id = ModelElementId.fromString(node.id());   // IRI identity — the gate, satisfied natively
        ModelElement element = ModelElement.create(id, typeName(node));
        project.addElement(element);
        for (JsonLdDocument.Property p : node.properties()) {
            writeProperty(project, element, p);
        }
        return id;
    }

    private void writeProperty(InMemoryProject project, ModelElement element, JsonLdDocument.Property p) {
        for (JsonLdDocument.Value v : p.values()) {
            if (v instanceof JsonLdDocument.Literal lit) {
                element.setAttribute(p.predicate(), lit.value());          // (single-valued shown; many-valued below)
            } else if (v instanceof JsonLdDocument.Ref ref) {
                element.references(p.predicate()).add(ModelElementId.fromString(ref.id())); // cross-reference
            } else if (v instanceof JsonLdDocument.Embedded emb) {
                element.references(p.predicate()).add(writeNode(project, emb.node()));       // containment child
            }
        }
    }

    private static String typeName(JsonLdDocument.JsonLdNode node) {
        return node.types().isEmpty() ? "jsonld:Resource" : node.types().get(0); // first @type; untyped → a generic
    }
}
```

## Adaptation #1 — RDF is set-by-default, so declare features unordered

The `ModelMapper` interface is only `metamodelId`/`toProject`/`toModel`; ordering is a *conflict* concern consumed
where merges run, so — exactly as `EmfModelMapping` carries EMF-specific extras beyond the interface — the JSON-LD
mapping exposes a companion
[`FeatureConflictPolicy`](../../repository-core/src/main/java/com/humanfactor/emf/repository/conflict/FeatureConflictPolicy.java)
derived from the document: every predicate is **unordered** unless it appeared as an `@list`.

```java
    /** Companion policy (adaptation #1): predicates are unordered sets unless @list makes them ordered. */
    public FeatureConflictPolicy conflictPolicy(JsonLdDocument model) {
        FeatureConflictPolicy.Builder b = FeatureConflictPolicy.builder();
        for (String predicate : orderedPredicatesUnion(model)) {
            b.ordered(predicate);          // @list → ordered
        }
        for (String predicate : plainPredicatesUnion(model)) {
            b.unordered(predicate);        // plain / @set → unordered (relaxes ordering conflicts to none)
        }
        return b.build();
    }
```

This is where the per-feature policy seam — built for EMF's `EReference.isOrdered()` — turns out to be the RDF knob
too, with the ordering *inverted* (EMF ordered-by-default; RDF unordered-by-default).

## Adaptation #2 — synthesize a containment spine

RDF is a flat graph; Vellum wants one container per object. The sketch's `toProject` already does it: a synthetic
`DOCUMENT_ROOT` (`jsonld:Document`) whose `jsonld:contains` list owns every top-level node, and embedding supplies
containment below that. `toModel` drops the root and re-emits its children as document roots. The root is a **spine
artifact, never round-tripped as data** — the mapper's round-trip law (below) is stated over the *document*, with the
synthetic root transparent to it. Cheap precisely because containment is a *distinguished reference kind* in the core,
not a separate mechanism.

## Two honest caveats (both from ADR 0009, made concrete here)

- **Blank nodes are the identity hole.** A node with a real IRI `@id` has stable identity across edits — the gate is
  met, and even out-of-band snapshot diffs are *sound* (matched by `@id`, no heuristic). A **blank node** (`_:b0`) gets
  a document-local id that is not stable across re-serialization — the same anonymous-object problem plain JSON has. The
  mapper must therefore either require IRI-identified nodes, or run a blank-node **skolemization/id-assignment** layer
  that mints and persists a stable IRI per blank node on first import. State this as a precondition, don't paper over it.
- **Change capture bifurcates.** Edited through a JSON-LD-/SHACL-aware editor that emits operations, fidelity is high;
  ingested as edited `.jsonld` files, operations are recovered by snapshot diff — *sound* for IRI nodes (matched by
  `@id`), but coarser than live editing. The mapper is the easy part; a change-capturing editor is the real work for
  high-fidelity history.

## Round-trip law and TCK

Same conformance law every mapper owes (ADR 0008): for any document `d`, `toModel(toProject(d))` equals `d` under
JSON-LD graph equality (`@id`-keyed, set-semantics for non-`@list` predicates, blank nodes matched by the assigned id);
and for any mapper-produced `Project p`, `toProject(toModel(p))` equals `p` element-for-element. This drops onto the
same round-trip TCK `EmfModelMapping` passes — the point of the exercise: a second, non-EMF mapper passing the *same*
neutral conformance test is what turns "the core is framework-neutral" from a claim into evidence.

```java
// TCK-style: a tiny two-node library document round-trips through the neutral Project.
JsonLdDocument doc = parse("""
  { "@context": "http://example.org/library",
    "@id": "urn:lib:1", "@type": "Library",
    "books": { "@id": "urn:book:1", "@type": "Book", "title": "EMF" } }""");
JsonLdModelMapping m = new JsonLdModelMapping("http://example.org/library");

Project p = m.toProject(doc);
assertEquals("http://example.org/library", m.metamodelId());
assertEquals("Book", p.element(ModelElementId.fromString("urn:book:1")).type()); // @type → type name
assertGraphEquals(doc, m.toModel(p));                                            // round-trip law
```

## What this sketch commits to (and doesn't)

It commits the *shape* — the `M` type, the mapping rules, the two adaptations, and where the companion policy lives. It
does **not** pick a JSON-LD library (expansion/flattening/compaction is delegated behind `JsonLdDocument`), implement
`toModel`, or handle the long tail (language-tagged literals as language-maps, `@reverse`, `@graph`/named-graphs as
multiple containment spines, datatype coercion via the context). Those are the module's real work; the seam above is
what makes them incremental rather than architectural.
