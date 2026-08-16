package com.humanfactor.emf.repository.clientkit.jsonld.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Embedded;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Literal;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Property;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The always-answers, low-fidelity positional fallback: assigned identity, nesting-as-containment, no references (ADR 0009). */
class PositionalBindingTest {

    private static final String SCHEMA = "http://example.org/anon";

    private static final String DOC = """
            { "title": "EMF",
              "pages": 320,
              "keywords": ["ecore", "mof"],
              "author": { "name": "Ada", "id": "not-trusted" },
              "chapters": [ { "heading": "Intro" }, { "heading": "Core" } ] }""";

    private static Property propNamed(Node node, String predicate) {
        return node.properties().stream().filter(p -> p.predicate().equals(predicate)).findFirst().orElseThrow();
    }

    @Test
    void assignsBlankIdentityAndInfersNoType() {
        Node root = PositionalBinding.toDocument(DOC, SCHEMA).roots().get(0);
        assertTrue(root.id().startsWith("_:"), "every object gets an assigned (blank) identity");
        assertNull(root.type(), "positional binding infers no type");
    }

    @Test
    void scalarsAreAttributesAndArraysAreOrdered() {
        Node root = PositionalBinding.toDocument(DOC, SCHEMA).roots().get(0);

        assertFalse(propNamed(root, "title").ordered(), "a lone scalar is a single unordered attribute");
        assertEquals("EMF", ((Literal) propNamed(root, "title").values().get(0)).value());
        assertEquals(320L, ((Literal) propNamed(root, "pages").values().get(0)).value());

        Property keywords = propNamed(root, "keywords");
        assertTrue(keywords.ordered(), "a JSON array is an ordered property");
        assertEquals(List.of("ecore", "mof"), keywords.values().stream().map(v -> ((Literal) v).value()).toList());
    }

    @Test
    void nestingIsContainmentAndNoFieldIsPrivilegedAsIdOrReference() {
        Node root = PositionalBinding.toDocument(DOC, SCHEMA).roots().get(0);

        // a nested object is a contained child, not a reference...
        Property author = propNamed(root, "author");
        assertFalse(author.ordered(), "a lone nested object is a single containment");
        Node authorNode = ((Embedded) author.values().get(0)).node();
        assertTrue(authorNode.id().startsWith("_:"), "the child too gets assigned identity");
        // ...and its "id" member is NOT trusted as identity — it is just another attribute.
        assertEquals("not-trusted", ((Literal) propNamed(authorNode, "id").values().get(0)).value());

        Property chapters = propNamed(root, "chapters");
        assertTrue(chapters.ordered(), "an array of objects is ordered containment");
        assertEquals(2, chapters.values().size());
        assertTrue(chapters.values().get(0) instanceof Embedded, "each array element nests");
    }

    @Test
    void projectsToaProjectWhoseElementsCarryTheAttributesAndContainment() {
        Project project = new JsonLdModelMapping(SCHEMA).toProject(PositionalBinding.toDocument(DOC, SCHEMA));

        List<ModelElement> elements = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            if (!id.equals(JsonLdModelMapping.DOCUMENT_ROOT)) { // skip the synthetic document-root owner
                elements.add(project.element(id));
            }
        }
        // 1 root + 1 author + 2 chapters = 4 assigned-identity elements.
        assertEquals(4, elements.size());
        ModelElement root = elements.stream()
                .filter(e -> "EMF".equals(e.getAttribute("title"))).findFirst().orElseThrow();
        assertEquals(320L, root.getAttribute("pages"));
        assertEquals(2, root.references("chapters").size()); // containment edges to the two chapters
        assertEquals(1, root.references("author").size());
    }

    @Test
    void aTopLevelArrayBecomesSeparateRoots() {
        JsonLdDocument doc = PositionalBinding.toDocument("""
                [ { "name": "Ada" }, { "name": "Ed" } ]""", SCHEMA);
        assertEquals(2, doc.roots().size());
        assertTrue(doc.roots().stream().allMatch(n -> n.id().startsWith("_:")), "each root gets assigned identity");
    }

    @Test
    void untypedNodesRoundTripBackToNullType() {
        JsonLdModelMapping mapper = new JsonLdModelMapping(SCHEMA);
        JsonLdDocument back = mapper.toModel(mapper.toProject(PositionalBinding.toDocument(DOC, SCHEMA)));
        assertTrue(back.roots().stream().allMatch(n -> n.type() == null), "the untyped marker lowers back to no @type");
    }
}
