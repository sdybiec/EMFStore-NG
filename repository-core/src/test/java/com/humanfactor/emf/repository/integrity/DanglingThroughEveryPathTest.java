package com.humanfactor.emf.repository.integrity;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElementId;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An element can be referenced through four structures, and {@link ReferentialIntegrityConstraint} once checked
 * one of them while promising "every reference target".
 *
 * <p>Measured before the fix, three of these four dangled silently — a deleted element still named by a feature
 * map or a keyed map produced zero violations. Each case here is a distinct path to the same defect, so a future
 * change that reintroduces the narrow walk fails on exactly the paths it drops rather than on all or none.
 */
class DanglingThroughEveryPathTest {

    private static final ModelElementId GONE = ModelElementId.fromString("gone");
    private static final ModelElementId HOLDER = ModelElementId.fromString("holder");

    /** Builds a project whose only edge to {@code gone} is the one {@code wire} creates, then deletes {@code gone}. */
    private static InMemoryProject danglingVia(Consumer<InMemoryModelElement> wire) {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement holder = new InMemoryModelElement(HOLDER, "Node");
        wire.accept(holder);
        p.addElement(holder);
        p.addElement(new InMemoryModelElement(GONE, "Node"));
        p.removeElement(GONE);
        return p;
    }

    private static void assertFlagged(String via, Consumer<InMemoryModelElement> wire) {
        List<IntegrityViolation> violations = new ReferentialIntegrityConstraint().check(danglingVia(wire));
        assertEquals(1, violations.size(), "a dangling " + via + " must be reported");
        assertTrue(violations.get(0).message().contains("gone"), "the message names the missing target");
        assertEquals(List.of(HOLDER, GONE), violations.get(0).elements());
    }

    @Test void danglingPlainReferenceIsFlagged() {
        assertFlagged("reference", e -> e.references("link").add(GONE));
    }

    @Test void danglingFeatureMapEntryIsFlagged() {
        assertFlagged("feature-map entry", e -> e.featureMap("content").add(FeatureMapEntry.ref("held", GONE)));
    }

    @Test void danglingMapValueIsFlagged() {
        assertFlagged("map value", e -> e.mapValues("byIsbn").put("isbn-1", MapValue.ref(GONE)));
    }

    /** The key case: this model permits element-valued map keys, so the key itself is a reference edge. */
    @Test void danglingMapKeyIsFlagged() {
        assertFlagged("map key", e -> e.mapValues("byOwner").put(GONE, MapValue.datatype("v")));
    }

    @Test void aPresentTargetIsNotFlaggedThroughAnyPath() {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement holder = new InMemoryModelElement(HOLDER, "Node");
        holder.references("link").add(GONE);
        holder.featureMap("content").add(FeatureMapEntry.ref("held", GONE));
        holder.mapValues("byIsbn").put("isbn-1", MapValue.ref(GONE));
        holder.mapValues("byOwner").put(GONE, MapValue.datatype("v"));
        p.addElement(holder);
        p.addElement(new InMemoryModelElement(GONE, "Node")); // present this time
        assertTrue(new ReferentialIntegrityConstraint().check(p).isEmpty(), "nothing dangles when the target exists");
    }
}
