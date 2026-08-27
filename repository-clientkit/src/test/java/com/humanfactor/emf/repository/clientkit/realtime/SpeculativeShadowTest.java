package com.humanfactor.emf.repository.clientkit.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The speculative overlay lifecycle (offline-client spec §10.6): speculate → reconcile-on-commit → or drop-on-abandon. */
class SpeculativeShadowTest {

    @Test
    void startsEmpty() {
        SpeculativeShadow shadow = new SpeculativeShadow();
        assertTrue(shadow.isEmpty());
        assertEquals(SpeculativeShadow.State.EMPTY, shadow.state());
        assertEquals(List.of(), shadow.preview());
    }

    @Test
    void speculativelyAppliedOpsShowInThePreview() {
        SpeculativeShadow shadow = new SpeculativeShadow();
        AbstractOperation a = op("a");
        AbstractOperation b = op("b");
        shadow.apply(a);
        shadow.apply(b);

        assertEquals(SpeculativeShadow.State.SPECULATING, shadow.state());
        assertEquals(2, shadow.size());
        assertEquals(List.of(a, b), shadow.preview());
    }

    @Test
    void reconcileReplacesTheSpeculationWithTheAuthoritativeOps() {
        SpeculativeShadow shadow = new SpeculativeShadow();
        shadow.apply(op("guessed1"));
        shadow.apply(op("guessed2"));

        AbstractOperation committed = op("committed");
        shadow.reconcileOnCommit(List.of(committed));

        assertEquals(SpeculativeShadow.State.RECONCILED, shadow.state());
        assertEquals(List.of(committed), shadow.preview(), "the committed change replaces the guess, not appends");
    }

    @Test
    void dropDiscardsEverything() {
        SpeculativeShadow shadow = new SpeculativeShadow();
        shadow.apply(op("a"));
        shadow.drop();

        assertEquals(SpeculativeShadow.State.DROPPED, shadow.state());
        assertTrue(shadow.isEmpty());
        assertEquals(List.of(), shadow.preview());
    }

    @Test
    void speculatingAgainAfterADropResumes() {
        SpeculativeShadow shadow = new SpeculativeShadow();
        shadow.apply(op("a"));
        shadow.drop();
        shadow.apply(op("b"));

        assertEquals(SpeculativeShadow.State.SPECULATING, shadow.state());
        assertFalse(shadow.isEmpty());
        assertEquals(1, shadow.size());
    }

    private static AbstractOperation op(String id) {
        return new AbstractOperation() {
            @Override public void apply(Project project) { }
            @Override public AbstractOperation reverse() { return this; }
            @Override public ModelElementId modelElementId() { return ModelElementId.fromString(id); }
        };
    }
}
