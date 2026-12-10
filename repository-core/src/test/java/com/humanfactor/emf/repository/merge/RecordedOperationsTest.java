package com.humanfactor.emf.repository.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * An operation a caller wrote by hand is recorded as the model holds it, so it undoes exactly. The browser engine
 * derives its base by undoing the pending edits; a wrong old value there silently changed the base (design ledger,
 * 2026-12-10).
 */
class RecordedOperationsTest {

    private static final ModelElementId LIB = ModelElementId.fromString("lib");
    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final ModelElementId GONE = ModelElementId.fromString("gone");

    private static InMemoryProject shelf() {
        InMemoryProject p = new InMemoryProject();
        ModelElement lib = ModelElement.create(LIB, "Library");
        lib.mapValues("byElement").put(BOOK, MapValue.datatype("seed"));
        p.addElement(lib);
        p.addElement(ModelElement.create(BOOK, "Book"));
        return p;
    }

    @Test
    void aWrongOldValueIsCorrectedSoTheEditUndoesToTheModelItWasMadeOn() {
        InMemoryProject before = shelf();
        InMemoryProject project = shelf();
        AbstractOperation written = new MapOperation(LIB, "byElement", BOOK, null, MapValue.datatype("mine"));

        AbstractOperation recorded = RecordedOperations.correctedAndApplied(written, project);

        assertEquals(MapValue.datatype("seed"), ((MapOperation) recorded).oldValue(), "the value the model held");
        assertEquals(MapValue.datatype("mine"), project.element(LIB).mapValues("byElement").get(BOOK), "and applied");
        recorded.reverse().apply(project);
        assertEquals(before, project, "undoing the recorded edit restores the model, which the written one did not");
    }

    @Test
    void aRemovalOfSomethingAbsentIsNeitherAppliedNorRecorded() {
        InMemoryProject project = shelf();
        InMemoryProject before = shelf();
        assertNull(RecordedOperations.correctedAndApplied(
                new MultiReferenceOperation(LIB, "items", false, 0, List.of(BOOK)), project));
        assertEquals(before, project);
    }

    @Test
    void anEdgeToAnAbsentElementIsKeptAsWritten() {
        // Unlike the merge's re-record, the recorder does not drop it: refusing it is the server's call.
        InMemoryProject project = shelf();
        AbstractOperation recorded = RecordedOperations.correctedAndApplied(
                new MultiReferenceOperation(LIB, "items", true, 0, List.of(GONE)), project);
        assertTrue(project.element(LIB).references("items").contains(GONE));
        assertEquals(List.of(GONE), ((MultiReferenceOperation) recorded).values());
    }
}
