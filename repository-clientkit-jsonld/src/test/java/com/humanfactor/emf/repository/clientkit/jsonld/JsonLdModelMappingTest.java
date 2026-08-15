package com.humanfactor.emf.repository.clientkit.jsonld;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Embedded;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Literal;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Property;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Ref;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Value;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Round-trip conformance for the JSON-LD {@link ModelMapper} implementation (ADR 0009 phase 2). */
class JsonLdModelMappingTest {

    private static final String CTX = "http://example.org/library";
    private final JsonLdModelMapping mapper = new JsonLdModelMapping(CTX);

    // --- fixtures -----------------------------------------------------------------------------------------------

    private static Node node(String id, String type, Property... props) {
        return new Node(id, type, List.of(props));
    }

    private static Property lit(String predicate, Object value) {
        return new Property(predicate, false, List.of(new Literal(value)));
    }

    private static Property refs(String predicate, boolean ordered, Value... values) {
        return new Property(predicate, ordered, List.of(values));
    }

    private static Property lits(String predicate, boolean ordered, Object... values) {
        List<Value> vs = new ArrayList<>();
        for (Object v : values) {
            vs.add(new Literal(v));
        }
        return new Property(predicate, ordered, vs);
    }

    private static Property propNamed(Node node, String predicate) {
        return node.properties().stream().filter(p -> p.predicate().equals(predicate)).findFirst().orElseThrow();
    }

    /** A small library: a Library that contains two books (@list) and cross-references a top-level curator. */
    private JsonLdDocument library() {
        Node book1 = node("urn:book:1", "Book", lit("title", "EMF"));
        Node book2 = node("urn:book:2", "Book", lit("title", "CRDTs"));
        Node curator = node("urn:person:1", "Person", lit("name", "Ada"));
        Node library = node("urn:lib:1", "Library",
                refs("books", true, new Embedded(book1), new Embedded(book2)),  // ordered containment
                refs("curator", false, new Ref("urn:person:1")));               // cross-reference to a root
        return new JsonLdDocument(CTX, List.of(library, curator));
    }

    // --- the law and the contract points ------------------------------------------------------------------------

    @Test
    void metamodelIdIsTheContextIri() {
        assertEquals(CTX, mapper.metamodelId());
    }

    @Test
    void toProjectExposesIdentityTypeAttributesAndReferences() {
        Project project = mapper.toProject(library());
        assertEquals("Book", project.element(ModelElementId.fromString("urn:book:1")).type()); // @type -> type name
        assertEquals("EMF", project.element(ModelElementId.fromString("urn:book:1")).getAttribute("title")); // literal
        // The library references its two books by their ids, in @list order.
        List<ModelElementId> books = project.element(ModelElementId.fromString("urn:lib:1")).references("books");
        assertEquals(List.of(ModelElementId.fromString("urn:book:1"), ModelElementId.fromString("urn:book:2")), books);
    }

    @Test
    void roundTripsThroughTheNeutralProject() {
        JsonLdDocument doc = library();
        JsonLdDocument back = mapper.toModel(mapper.toProject(doc));
        assertEquals(doc.canonical(), back.canonical(), "toModel(toProject(d)) equals d");
    }

    @Test
    void preservesTheEmbedVsReferenceSplit() {
        JsonLdDocument back = mapper.toModel(mapper.toProject(library()));
        Node library = back.roots().stream().filter(n -> n.id().equals("urn:lib:1")).findFirst().orElseThrow();
        // books is embedded (containment); curator is a bare reference.
        Property books = library.properties().stream().filter(p -> p.predicate().equals("books")).findFirst().orElseThrow();
        Property curator = library.properties().stream().filter(p -> p.predicate().equals("curator")).findFirst().orElseThrow();
        assertTrue(books.values().get(0) instanceof Embedded, "an embedded child round-trips as containment");
        assertTrue(curator.values().get(0) instanceof Ref, "a bare @id round-trips as a cross-reference");
    }

    @Test
    void preservesListOrderingAndSetness() {
        JsonLdDocument back = mapper.toModel(mapper.toProject(library()));
        Node library = back.roots().stream().filter(n -> n.id().equals("urn:lib:1")).findFirst().orElseThrow();
        Property books = library.properties().stream().filter(p -> p.predicate().equals("books")).findFirst().orElseThrow();
        Property curator = library.properties().stream().filter(p -> p.predicate().equals("curator")).findFirst().orElseThrow();
        assertTrue(books.ordered(), "@list stays ordered");
        assertFalse(curator.ordered(), "a plain reference stays an unordered set");
        assertEquals(List.of("urn:book:1", "urn:book:2"),
                books.values().stream().map(v -> ((Embedded) v).node().id()).toList()); // order preserved
    }

    @Test
    void conflictPolicyDefaultsReferencePredicatesUnorderedExceptList() {
        FeatureConflictPolicy policy = mapper.conflictPolicy(library());
        assertTrue(policy.isOrdered("books"), "@list predicate is ordered");
        assertFalse(policy.isOrdered("curator"), "a plain reference predicate is unordered (RDF set)");
    }

    @Test
    void supportsanUntypedNode() {
        JsonLdDocument doc = new JsonLdDocument(CTX, List.of(node("urn:x:1", null, lit("label", "anon"))));
        JsonLdDocument back = mapper.toModel(mapper.toProject(doc));
        assertEquals(doc.canonical(), back.canonical());
        assertEquals(null, back.roots().get(0).type());
    }

    @Test
    void roundTripsMultiValuedLiterals() {
        // A book with an ordered @list of keywords and an unordered set of tags — both many-valued literal predicates.
        JsonLdDocument doc = new JsonLdDocument(CTX, List.of(node("urn:book:1", "Book",
                lit("title", "EMF"),
                lits("keywords", true, "ecore", "mof"),   // @list — order significant
                lits("tags", false, "beta", "sample"))));  // set — order insignificant

        JsonLdDocument back = mapper.toModel(mapper.toProject(doc));
        assertEquals(doc.canonical(), back.canonical());

        Node book = back.roots().get(0);
        Property keywords = propNamed(book, "keywords");
        assertTrue(keywords.ordered(), "@list stays ordered");
        assertEquals(List.of("ecore", "mof"),
                keywords.values().stream().map(v -> ((Literal) v).value()).toList()); // order preserved
        assertFalse(propNamed(book, "tags").ordered(), "a plain multi-literal stays an unordered set");
        assertEquals("EMF", ((Literal) propNamed(book, "title").values().get(0)).value()); // single literal unaffected
    }

    @Test
    void conflictPolicyOrdersaMultiValuedListLiteral() {
        JsonLdDocument doc = new JsonLdDocument(CTX, List.of(node("urn:book:1", "Book",
                lits("keywords", true, "ecore", "mof"),
                lits("tags", false, "beta", "sample"),
                lit("title", "EMF"))));
        FeatureConflictPolicy policy = mapper.conflictPolicy(doc);
        assertTrue(policy.isOrdered("keywords"), "@list literal predicate is ordered");
        assertFalse(policy.isOrdered("tags"), "a plain multi-literal predicate is unordered");
    }

    @Test
    void roundTripsLanguageAndDatatypeTaggedLiterals() {
        // A single language-tagged title, and a many-valued predicate mixing a datatype-tagged and a plain literal.
        JsonLdDocument doc = new JsonLdDocument(CTX, List.of(node("urn:book:1", "Book",
                new Property("title", false, List.of(new Literal("Le Rossignol", null, "fr"))),
                new Property("identifiers", true, List.of(
                        new Literal("42", "http://www.w3.org/2001/XMLSchema#integer", null),
                        new Literal("plain"))))));

        JsonLdDocument back = mapper.toModel(mapper.toProject(doc));
        assertEquals(doc.canonical(), back.canonical());

        Node book = back.roots().get(0);
        Literal title = (Literal) propNamed(book, "title").values().get(0);
        assertEquals("Le Rossignol", title.value());
        assertEquals("fr", title.language());
        assertEquals(null, title.datatype());

        List<Value> ids = propNamed(book, "identifiers").values();
        Literal typed = (Literal) ids.get(0);
        assertEquals("42", typed.value());
        assertEquals("http://www.w3.org/2001/XMLSchema#integer", typed.datatype());
        assertEquals(null, typed.language());
        assertEquals(null, ((Literal) ids.get(1)).datatype()); // the plain literal stays untagged
    }

    @Test
    void roundTripsaPredicateMixingLiteralsAndNodeValues() {
        // "related" holds, in order: a literal, an embedded node, a bare ref, a literal — the interleaving must survive.
        Node child = node("urn:note:1", "Note", lit("text", "see also"));
        JsonLdDocument doc = new JsonLdDocument(CTX, List.of(
                node("urn:book:1", "Book", new Property("related", true, List.of(
                        new Literal("a string"),
                        new Embedded(child),
                        new Ref("urn:book:2"),
                        new Literal("another")))),
                node("urn:book:2", "Book", lit("title", "Vol II"))));

        JsonLdDocument back = mapper.toModel(mapper.toProject(doc));
        assertEquals(doc.canonical(), back.canonical());

        Node book = back.roots().stream().filter(n -> n.id().equals("urn:book:1")).findFirst().orElseThrow();
        List<Value> related = propNamed(book, "related").values();
        assertTrue(related.get(0) instanceof Literal, "position 0 is a literal");
        assertTrue(related.get(1) instanceof Embedded, "position 1 is the embedded node");
        assertTrue(related.get(2) instanceof Ref, "position 2 is the bare reference");
        assertTrue(related.get(3) instanceof Literal, "position 3 is a literal");
        assertEquals("urn:note:1", ((Embedded) related.get(1)).node().id());
        assertEquals("urn:book:2", ((Ref) related.get(2)).id());
    }

    @Test
    void skolemizesAndRoundTripsBlankNodes() {
        // A blank node embedded under the book, and a bare reference to another blank node — both round-trip as blanks.
        Node blankAuthor = node("_:b0", "Person", lit("name", "Anon"));
        JsonLdDocument doc = new JsonLdDocument(CTX, List.of(
                node("urn:book:1", "Book",
                        refs("author", false, new Embedded(blankAuthor)),
                        refs("editor", false, new Ref("_:b1"))),
                node("_:b1", "Person", lit("name", "Ed"))));

        JsonLdDocument back = mapper.toModel(mapper.toProject(doc));
        assertEquals(doc.canonical(), back.canonical(), "blank labels are restored on the way out");

        // Internally the blank node is a stable Skolem URN, not the fragile "_:b0" label.
        Project project = mapper.toProject(doc);
        assertTrue(project.contains(ModelElementId.fromString("urn:vellum:genid:b0")), "blank node skolemized");
        assertFalse(project.contains(ModelElementId.fromString("_:b0")), "the raw blank label is not an id");

        Node book = back.roots().stream().filter(n -> n.id().equals("urn:book:1")).findFirst().orElseThrow();
        assertEquals("_:b0", ((Embedded) propNamed(book, "author").values().get(0)).node().id());
        assertEquals("_:b1", ((Ref) propNamed(book, "editor").values().get(0)).id());
    }

    @Test
    void aLiteralHasAtMostOneOfTypeOrLanguage() {
        assertThrows(IllegalArgumentException.class, () -> new Literal("x", "urn:dt", "en"));
    }

    @Test
    void toModelRejectsaProjectWithoutTheDocumentRoot() {
        assertThrows(IllegalArgumentException.class, () -> mapper.toModel(new InMemoryProject()));
    }
}
