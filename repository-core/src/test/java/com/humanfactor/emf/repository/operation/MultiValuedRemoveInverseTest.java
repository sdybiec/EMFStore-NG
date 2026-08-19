package com.humanfactor.emf.repository.operation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Regression: a multi-valued {@code remove} is the <b>index-precise</b> inverse of the index-based {@code add}, so
 * {@code reverse(add)} restores the exact prior list — including order — even when a value repeats. This is the fix for
 * the convergence bug the offline torture harness surfaced ({@code docs/design/offline-torture-test-harness.md}): the
 * remove branch used to be {@code removeAll(values)} (deleting every occurrence, ignoring the recorded index), which
 * broke the algebra axiom {@code (m + o) + o⁻¹ == m} for duplicate-valued features and left operation-based merge
 * divergent. Reachable via non-unique (bag) attributes and via JSON-LD / Rubric / neutral references.
 */
class MultiValuedRemoveInverseTest {

    private static ModelElementId id(String s) {
        return ModelElementId.fromString(s);
    }

    private static ModelElement freshElement(Project p) {
        ModelElement e = ModelElement.create(id("e"), "T");
        p.addElement(e);
        return e;
    }

    @Test
    void referenceAddReverseRestoresAListThatAlreadyHeldTheValue() {
        Project p = new InMemoryProject();
        ModelElement e = freshElement(p);
        e.references("f").add(id("X")); // base: [X]

        AbstractOperation add = new MultiReferenceOperation(id("e"), "f", true, 1, List.of(id("X")));
        add.apply(p);
        assertEquals(List.of(id("X"), id("X")), e.references("f"), "add inserts one occurrence -> [X, X]");
        add.reverse().apply(p);
        assertEquals(List.of(id("X")), e.references("f"), "reverse removes the added occurrence, not all -> [X]");
    }

    @Test
    void referenceAddReverseRestoresExactOrderWhenTheValueRepeatsAcrossPositions() {
        Project p = new InMemoryProject();
        ModelElement e = freshElement(p);
        e.references("f").addAll(List.of(id("X"), id("Y"))); // base: [X, Y]

        AbstractOperation add = new MultiReferenceOperation(id("e"), "f", true, 2, List.of(id("X")));
        add.apply(p);
        assertEquals(List.of(id("X"), id("Y"), id("X")), e.references("f")); // [X, Y, X]
        add.reverse().apply(p);
        // Positional removal takes the X at index 2; first-occurrence removal would have wrongly yielded [Y, X].
        assertEquals(List.of(id("X"), id("Y")), e.references("f"), "reverse restores the exact prior order [X, Y]");
    }

    @Test
    void attributeAddReverseRestoresABagThatAlreadyHeldTheValue() {
        Project p = new InMemoryProject();
        ModelElement e = freshElement(p);
        e.attributeValues("a").add("X"); // base: [X] (legal for a non-unique / bag attribute)

        AbstractOperation add = new MultiAttributeOperation(id("e"), "a", true, 1, List.of("X"));
        add.apply(p);
        assertEquals(List.of("X", "X"), e.attributeValues("a"));
        add.reverse().apply(p);
        assertEquals(List.of("X"), e.attributeValues("a"));
    }

    @Test
    void plainRemoveDeletesOnlyTheOccurrenceAtItsRecordedIndex() {
        Project p = new InMemoryProject();
        ModelElement e = freshElement(p);
        e.references("f").addAll(List.of(id("X"), id("Y"), id("X"))); // [X, Y, X]

        // A remove recorded at index 0 (as ApiChangeRecorder/notification would) deletes that occurrence only.
        new MultiReferenceOperation(id("e"), "f", false, 0, List.of(id("X"))).apply(p);
        assertEquals(List.of(id("Y"), id("X")), e.references("f"));
    }
}
