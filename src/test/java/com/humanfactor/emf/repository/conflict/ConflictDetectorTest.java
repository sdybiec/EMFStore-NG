package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConflictDetectorTest {

    private final ModelElementId e = ModelElementId.fromString("e");

    @Test
    void detectFindsHardConflictBetweenOverlappingEdits() {
        ConflictDetector detector = new ConflictDetector(new FineGrainedConflictStrategy());
        List<AbstractOperation> local = List.of(new AttributeOperation(e, "title", "a", "local"));
        List<AbstractOperation> incoming = List.of(new AttributeOperation(e, "title", "a", "incoming"));

        ConflictResult result = detector.detect(incoming, local);
        assertTrue(result.hasHardConflict());
        assertEquals(1, result.conflicts().size());
    }

    @Test
    void detectFindsNoConflictBetweenDisjointEdits() {
        ConflictDetector detector = new ConflictDetector(new FineGrainedConflictStrategy());
        List<AbstractOperation> local = List.of(new AttributeOperation(e, "title", "a", "local"));
        List<AbstractOperation> incoming = List.of(new AttributeOperation(e, "subtitle", null, "incoming"));

        assertFalse(detector.detect(incoming, local).hasConflict());
    }

    @Test
    void requiresClosureIsTransitive() {
        // setTitle requires create(e); build a universe and check closure pulls in the create.
        AbstractOperation create = new CreateDeleteOperation(ModelElement.create(e, "Book"), false);
        AbstractOperation setTitle = new AttributeOperation(e, "title", null, "b");
        AbstractOperation unrelated = new AttributeOperation(
                ModelElementId.fromString("other"), "x", null, "y");

        ConflictDetector detector = new ConflictDetector(new FineGrainedConflictStrategy());
        Set<AbstractOperation> closure = detector.requiresClosure(setTitle, List.of(create, unrelated));

        assertTrue(closure.contains(create));
        assertFalse(closure.contains(unrelated));
    }

    @Test
    void configSwapsStrategyAtRuntime() {
        ConflictDetectionConfig config = new ConflictDetectionConfig(new FineGrainedConflictStrategy());
        ConflictDetector detector = new ConflictDetector(config);
        AbstractOperation a = new AttributeOperation(e, "title", "a", "b");
        AbstractOperation b = new AttributeOperation(e, "subtitle", null, "c");
        assertFalse(detector.conflicts(a, b).isConflict());

        config.setStrategy(new AlwaysTrueConflictStrategy());
        assertTrue(detector.conflicts(a, b).isConflict()); // now everything conflicts
    }
}
