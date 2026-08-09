package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.conflict.ConflictResult;
import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.DESCRIPTION;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.NAME;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.between;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.detect;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.id;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Harvested from EMFStore's {@code ConflictDetectionAttributeTest} (conflictdetection.test): the catalog of
 * attribute-vs-attribute conflict cases. Re-expressed as direct {@link AttributeOperation}s against Vellum's
 * fine-grained detector.
 *
 * <p><b>Divergence surfaced by the harvest.</b> EMFStore's {@code noConflictAttributeSameValue} asserts that
 * two edits setting the <em>same</em> feature to the <em>same</em> value still form a conflict bucket (it
 * conflicts on the feature regardless of value). Vellum deliberately differs: convergent same-value edits are
 * {@link Severity#NONE} (see {@code FineGrainedConflictStrategy}). The harvested case below is written to
 * Vellum's — arguably better — semantics, with the divergence recorded here.
 */
class AttributeConflictHarvestTest {

    private final AbstractOperation setName1 = new AttributeOperation(id("actor"), NAME, "old", "change-1");
    private final AbstractOperation setName2 = new AttributeOperation(id("actor"), NAME, "old", "change-2");

    @Test
    void twoEditsToTheSameAttributeConflict() {
        // EMFStore: conflictAttribute — same element + feature, different values → one conflict.
        ConflictResult result = detect(List.of(setName1), List.of(setName2));
        assertTrue(result.hasHardConflict());
        assertEquals(1, result.conflicts().size());
    }

    @Test
    void conflictDetectionIsSymmetric() {
        // EMFStore asserts getConflicts(a,b).size() == getConflicts(b,a).size().
        assertEquals(detect(List.of(setName1), List.of(setName2)).conflicts().size(),
                detect(List.of(setName2), List.of(setName1)).conflicts().size());
    }

    @Test
    void editsToDifferentAttributesOfTheSameElementDoNotConflict() {
        // EMFStore: noConflictAttribute — name vs description on the same element → no conflict.
        AbstractOperation setDescription = new AttributeOperation(id("actor"), DESCRIPTION, null, "unrelated");
        assertFalse(detect(List.of(setName1), List.of(setDescription)).hasConflict());
    }

    @Test
    void editsToTheSameAttributeOfDifferentElementsDoNotConflict() {
        // EMFStore: testAttributeWithAttributeConflict, step 1 — same feature, different element ids.
        AbstractOperation setOtherName = new AttributeOperation(id("other"), NAME, "old", "change-2");
        assertEquals(Severity.NONE, between(setName1, setOtherName));
    }

    @Test
    void sameValueEditsToTheSameAttributeConverge() {
        // EMFStore: noConflictAttributeSameValue asserts a conflict here; Vellum converges (see class javadoc).
        AbstractOperation setNameSame = new AttributeOperation(id("actor"), NAME, "old", "change-1");
        assertEquals(Severity.NONE, between(setName1, setNameSame));
        assertFalse(detect(List.of(setName1), List.of(setNameSame)).hasConflict());
    }

    @Test
    void theFineGrainedTableForAttributes() {
        // EMFStore: testAttributeWithAttributeConflict — the three-step truth table on raw operations.
        AbstractOperation a = new AttributeOperation(id("e1"), "f", "old", "new");
        AbstractOperation differentElement = new AttributeOperation(id("e2"), "f", "old", "new");
        AbstractOperation differentFeature = new AttributeOperation(id("e1"), "f2", "old", "new");
        AbstractOperation sameElementAndFeature = new AttributeOperation(id("e1"), "f", "old", "newer");

        assertFalse(between(a, differentElement).isConflict());  // different element → no conflict
        assertFalse(between(a, differentFeature).isConflict());  // different feature → no conflict
        assertTrue(between(a, sameElementAndFeature).isConflict()); // same element + feature → conflict
    }
}
