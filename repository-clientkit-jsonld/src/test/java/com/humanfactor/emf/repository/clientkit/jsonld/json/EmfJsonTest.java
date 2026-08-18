package com.humanfactor.emf.repository.clientkit.jsonld.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Embedded;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Literal;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Property;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Ref;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Lifting an emfjson (id-mode, EMF-decoupled) document into a JsonLdDocument, and on to a Project (ADR 0009). */
class EmfJsonTest {

    private static final String MM = "https://example.org/metamodels/extlibrary/1.0";

    /** A Library containing two Books and a Writer; a Book has an attribute array and a cross-reference to the Writer. */
    private static final String LIBRARY = """
            { "@id": "lib", "type": "Library", "name": "City Library",
              "books": [
                { "@id": "b1", "type": "Book", "title": "Analytical Engine",
                  "tags": ["engineering", "history"], "author": { "$ref": "w1" } },
                { "@id": "b2", "type": "Book", "title": "Notes" } ],
              "writers": [ { "@id": "w1", "type": "Writer", "fullName": "Ada Lovelace" } ] }""";

    private static Property propNamed(Node node, String predicate) {
        return node.properties().stream().filter(p -> p.predicate().equals(predicate)).findFirst().orElseThrow();
    }

    @Test
    void liftsIdTypeAndTheValueInspectedFeatureKinds() {
        JsonLdDocument doc = EmfJson.toDocument(LIBRARY, MM);

        // one containment-tree root — the Library.
        assertEquals(List.of("lib"), doc.roots().stream().map(Node::id).toList());
        Node lib = doc.roots().get(0);
        assertEquals("Library", lib.type());
        assertEquals("City Library", ((Literal) propNamed(lib, "name").values().get(0)).value());

        // `books` is containment (nested objects), ordered because it is a JSON array.
        Property books = propNamed(lib, "books");
        assertTrue(books.ordered(), "a JSON array lifts to an ordered property");
        List<Node> bookNodes = books.values().stream().map(v -> ((Embedded) v).node()).toList();
        assertEquals(List.of("b1", "b2"), bookNodes.stream().map(Node::id).toList());

        Node b1 = bookNodes.get(0);
        assertEquals("Analytical Engine", ((Literal) propNamed(b1, "title").values().get(0)).value());
        // an attribute array → ordered datatype values.
        assertEquals(List.of("engineering", "history"),
                propNamed(b1, "tags").values().stream().map(v -> ((Literal) v).value()).toList());
        // a `{"$ref": …}` object → a cross-reference, unwrapped to the bare id.
        assertEquals("w1", ((Ref) propNamed(b1, "author").values().get(0)).id());
    }

    @Test
    void projectsToaProjectWithRealIdentityTypeContainmentAndReferences() {
        Project project = new JsonLdModelMapping(MM).toProject(EmfJson.toDocument(LIBRARY, MM));

        assertEquals("Library", project.element(ModelElementId.fromString("lib")).type());
        assertEquals("Analytical Engine",
                project.element(ModelElementId.fromString("b1")).getAttribute("title"));
        // the cross-reference resolves to the contained Writer element.
        assertEquals(List.of(ModelElementId.fromString("w1")),
                project.element(ModelElementId.fromString("b1")).references("author"));
        // a contained child is a first-class element.
        assertEquals("Writer", project.element(ModelElementId.fromString("w1")).type());
        assertEquals("Ada Lovelace", project.element(ModelElementId.fromString("w1")).getAttribute("fullName"));
    }

    @Test
    void decouplesaRawEClassUriAndMintsaBlankIdWhenAbsent() {
        // raw-emfjson onboarding: an `eClass` URI decouples to its fragment; a missing @id gets a skolem-blank id.
        Node node = EmfJson.toDocument("""
                { "eClass": "http://www.eclipse.org/emf/2002/Ecore//EClass", "name": "x" }""", MM)
                .roots().get(0);
        assertEquals("EClass", node.type());
        assertTrue(node.id().startsWith("_:"), "an object with no @id gets a blank id, skolemized on mapping");
    }
}
