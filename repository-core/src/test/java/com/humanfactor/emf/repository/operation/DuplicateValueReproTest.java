package com.humanfactor.emf.repository.operation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

/**
 * Known-bug reproduction (disabled until fixed) — the root cause the offline torture harness surfaced
 * ({@code docs/design/offline-torture-test-harness.md}, "Findings").
 *
 * <p>{@link MultiReferenceOperation#apply} and {@link MultiAttributeOperation#apply} implement the <em>remove</em>
 * branch as {@code list.removeAll(values)} — it deletes <b>every</b> occurrence of the value, ignoring the recorded
 * {@code index}. But the <em>add</em> branch is {@code list.addAll(index, values)} — it inserts <b>one</b> occurrence
 * at a position. So {@code remove} is not the faithful inverse of {@code add} once a value occurs more than once:
 * {@code reverse(add X)} over {@code [X, X]} yields {@code []} instead of {@code [X]}, breaking the algebra axiom
 * {@code (m + o) + o⁻¹ == m} that {@link com.humanfactor.emf.repository.merge.Merger}'s rerecord phase relies on —
 * hence concurrent same-value adds do not converge.
 *
 * <p>Reachability: EMF references default {@code unique=true}, so the notification recorder never emits a duplicate
 * reference add; but EMF <b>attributes default {@code unique=false} (bags)</b>, and JSON-LD / Rubric / the neutral API
 * allow duplicate references — so this is user-reachable, not merely a neutral-model artifact.
 *
 * <p>Fix direction: make the remove branch index/occurrence-precise — remove exactly {@code values.size()} elements
 * starting at {@code index} (the true inverse of {@code addAll(index, values)}). Re-enable this test with that change.
 */
@Disabled("known bug: multi-valued remove is removeAll, not the index-precise inverse of add — see design note")
class DuplicateValueReproTest {

    private static ModelElementId id(String s) {
        return ModelElementId.fromString(s);
    }

    @Test
    void reverseOfAddIsNotFaithfulWhenTheValueAlreadyOccurs_reference() {
        Project p = new InMemoryProject();
        ModelElement e = ModelElement.create(id("e"), "T");
        p.addElement(e);
        e.references("f").add(id("X")); // base: f = [X]

        AbstractOperation add = new MultiReferenceOperation(id("e"), "f", true, 1, List.of(id("X")));
        add.apply(p);
        assertEquals(List.of(id("X"), id("X")), e.references("f"), "add inserts one occurrence -> [X, X]");

        add.reverse().apply(p);
        assertEquals(List.of(id("X")), e.references("f"), "reverse(add X) should restore [X], not remove-all to []");
    }

    @Test
    void reverseOfAddIsNotFaithfulWhenTheValueAlreadyOccurs_attribute() {
        Project p = new InMemoryProject();
        ModelElement e = ModelElement.create(id("e"), "T");
        p.addElement(e);
        e.attributeValues("a").add("X"); // base: a = [X] (a legal EMF non-unique / bag attribute)

        AbstractOperation add = new MultiAttributeOperation(id("e"), "a", true, 1, List.of("X"));
        add.apply(p);
        assertEquals(List.of("X", "X"), e.attributeValues("a"));

        add.reverse().apply(p);
        assertEquals(List.of("X"), e.attributeValues("a"), "reverse(add X) should restore [X], not remove-all to []");
    }
}
