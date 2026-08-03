package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The JSON wire codec (spec §3.2): every operation kind, typed attribute value, model
 * element, project, and change package survives a write → parse → decode round trip
 * unchanged — independent of any network.
 */
class WireCodecTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");
    private final LogMessage log = new LogMessage("scott", Instant.EPOCH, "edit");

    private AbstractOperation roundTrip(AbstractOperation op) {
        return WireCodec.decodeOp(Json.parse(Json.write(WireCodec.encodeOp(op))));
    }

    @Test
    void attributeValuesPreserveTheirExactJavaType() {
        assertEquals(new AttributeOperation(book, "title", "old", "new"),
                roundTrip(new AttributeOperation(book, "title", "old", "new")));

        AbstractOperation intOp = roundTrip(new AttributeOperation(book, "copies", null, 3));
        assertEquals(new AttributeOperation(book, "copies", null, 3), intOp);
        assertEquals(Integer.class, ((AttributeOperation) intOp).newValue().getClass()); // not widened to Long

        assertEquals(new AttributeOperation(book, "inPrint", null, Boolean.TRUE),
                roundTrip(new AttributeOperation(book, "inPrint", null, Boolean.TRUE)));
        assertEquals(new AttributeOperation(book, "isbn", null, 9780262045630L),
                roundTrip(new AttributeOperation(book, "isbn", null, 9780262045630L)));
        assertEquals(new AttributeOperation(book, "price", null, 39.95d),
                roundTrip(new AttributeOperation(book, "price", null, 39.95d)));
    }

    @Test
    void referenceOperationsRoundTrip() {
        assertEquals(new SingleReferenceOperation(book, "editor", null, author),
                roundTrip(new SingleReferenceOperation(book, "editor", null, author)));
        assertEquals(new SingleReferenceOperation(book, "editor", true, "edits", author, null),
                roundTrip(new SingleReferenceOperation(book, "editor", true, "edits", author, null)));
        assertEquals(new MultiReferenceOperation(book, "authors", true, 2, List.of(author)),
                roundTrip(new MultiReferenceOperation(book, "authors", true, 2, List.of(author))));
        assertEquals(new MReferenceMoveOperation(book, "authors", author, 3, 1),
                roundTrip(new MReferenceMoveOperation(book, "authors", author, 3, 1)));
    }

    @Test
    void createDeleteEmbedsTheElementGraph() {
        ModelElement e = ModelElement.create(author, "Author");
        e.setAttribute("name", "Ada");
        e.setAttribute("works", 7);
        e.references("wrote").add(book);
        assertEquals(new CreateDeleteOperation(e, false), roundTrip(new CreateDeleteOperation(e, false)));
        assertEquals(new CreateDeleteOperation(e, true), roundTrip(new CreateDeleteOperation(e, true)));
    }

    @Test
    void compositePreservesNestedStructure() {
        CompositeOperation c = new CompositeOperation(List.of(
                new AttributeOperation(book, "title", null, "X"),
                new CompositeOperation(List.of(
                        new AttributeOperation(book, "subtitle", null, "Y"),
                        new SingleReferenceOperation(book, "editor", null, author)))));
        assertEquals(c, roundTrip(c));
    }

    @Test
    void changePackageAndProjectRoundTrip() {
        ChangePackage cp = new ChangePackage(List.of(
                new AttributeOperation(book, "title", null, "EMF"),
                new MultiReferenceOperation(book, "authors", true, 0, List.of(author))), log);
        assertEquals(cp.operations(),
                WireCodec.decodeChangePackage(Json.parse(Json.write(WireCodec.encodeChangePackage(cp)))).operations());

        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(book, "Book");
        b.setAttribute("title", "EMF");
        b.references("authors").add(author);
        p.addElement(b);
        p.addElement(ModelElement.create(author, "Author"));
        Project decoded = WireCodec.decodeProject(Json.parse(Json.write(WireCodec.encodeProject(p))));
        assertEquals(p, decoded);
    }

    @Test
    void jsonHandlesEscapesAndNesting() {
        Object v = Json.parse(Json.write(Json.obj(
                "s", "quote:\" backslash:\\ newline:\n tab:\t",
                "n", 42L, "d", 3.5d, "b", true, "nil", null,
                "arr", List.of("a", 1L, false))));
        assertEquals("quote:\" backslash:\\ newline:\n tab:\t", ((java.util.Map<?, ?>) v).get("s"));
        assertEquals(List.of("a", 1L, false), ((java.util.Map<?, ?>) v).get("arr"));
    }
}
