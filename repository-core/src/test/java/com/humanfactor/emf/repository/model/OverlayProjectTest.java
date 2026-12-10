package com.humanfactor.emf.repository.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * What an {@link OverlayProject} owes the merge that runs on it, apart from what the merge tests show: it copies only
 * what is written, it never writes its base, and the two questions a live base answers differently — who refers to
 * an element, and whether a move closes a cycle — are answered on the overlay's own state.
 */
class OverlayProjectTest {

    private static ModelElementId id(String s) {
        return ModelElementId.fromString(s);
    }

    /** A library holding three items, the first naming the second. */
    private static InMemoryProject base() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(id("lib"), "Library"));
        for (String i : List.of("i0", "i1", "i2")) {
            p.addElement(ModelElement.create(id(i), "Item"));
            p.element(id("lib")).references("items").add(id(i));
        }
        p.element(id("i0")).references("refs").add(id("i1"));
        return p;
    }

    @Test
    void readingCopiesNothingAndWritingCopiesOnlyWhatIsWritten() {
        InMemoryProject base = base();
        InMemoryProject before = base.copy();
        OverlayProject overlay = new OverlayProject(base);
        overlay.elementForReading(id("i0"));
        overlay.elementIds().forEach(overlay::elementForReading);
        assertTrue(overlay.isUntouched(), "reads copy nothing");
        overlay.element(id("i2")).setAttribute("title", "new");
        overlay.removeElement(id("i1"));
        overlay.addElement(ModelElement.create(id("i3"), "Item"));
        assertEquals(Set.of(id("i2"), id("i3")), overlay.writtenIds());
        assertEquals(Set.of(id("i1")), overlay.removedIds());
        assertEquals(before, base, "the base is never written");
        assertFalse(overlay.contains(id("i1")));
        assertNull(overlay.element(id("i1")));
        assertEquals(List.of(id("lib"), id("i0"), id("i2"), id("i3")), list(overlay.elementIds()));
    }

    /**
     * A presence snapshot answers for the moment it was taken, and {@code goneBy} finds every id present then and absent
     * later, whichever way it went: a base element removed later, one created earlier and removed later, and not one
     * removed and then added back. The removal log keeps every id removed while present, including one added back.
     */
    @Test
    void presenceIsFrozenAndGoneByFindsEveryWayOut() {
        OverlayProject overlay = new OverlayProject(base());
        overlay.addElement(ModelElement.create(id("fresh"), "Item"));
        overlay.removeElement(id("i2"));
        OverlayProject.Presence before = overlay.presence();
        overlay.removeElement(id("i0"));                         // a base element, removed after the snapshot
        overlay.removeElement(id("fresh"));                      // created before the snapshot, removed after
        overlay.removeElement(id("i1"));                         // removed, then back
        overlay.addElement(ModelElement.create(id("i1"), "Item"));
        overlay.addElement(ModelElement.create(id("late"), "Item"));
        OverlayProject.Presence after = overlay.presence();

        assertTrue(before.contains(id("i0")), "the snapshot does not see later removals");
        assertTrue(before.contains(id("fresh")));
        assertFalse(before.contains(id("i2")));
        assertFalse(before.contains(id("late")), "nor later creations");
        assertEquals(Set.of(id("i0"), id("fresh")), before.goneBy(after));
        assertEquals(Set.of(id("i2"), id("i0"), id("fresh"), id("i1")), overlay.everRemovedIds());
    }

    @Test
    void referrersAreTheOverlaysNotTheBases() {
        OverlayProject overlay = new OverlayProject(base());
        // The library holds every item through "items", so it refers to i1 throughout.
        assertEquals(Set.of(id("lib"), id("i0")), overlay.referrersOf(Set.of(id("i1"))));
        overlay.element(id("i0")).references("refs").clear();          // a referrer rewritten away
        overlay.element(id("i2")).references("refs").add(id("i1"));    // a base element rewritten to refer
        ModelElement created = ModelElement.create(id("i3"), "Item");  // a created element that refers
        created.references("refs").add(id("i1"));
        overlay.addElement(created);
        assertEquals(Set.of(id("lib"), id("i2"), id("i3")), overlay.referrersOf(Set.of(id("i1"))));
        overlay.removeElement(id("i2"));                                // a referrer removed
        assertEquals(Set.of(id("lib"), id("i3")), overlay.referrersOf(Set.of(id("i1"))));
    }

    @Test
    void aCycleIsJudgedOnTheOverlayWithTheBasesContainment() {
        InMemoryProject plain = base();
        Project containing = new Delegating(plain) {
            @Override
            public boolean containsThrough(String type, String feature) {
                return "items".equals(feature) || "parts".equals(feature);
            }
        };
        OverlayProject overlay = new OverlayProject(containing);
        assertFalse(overlay.closesContainmentCycle(id("i0"), id("i1")), "nothing nests yet");
        // On the overlay only: i1 now holds i0 as a part. Putting i1 under i0 would close a cycle.
        overlay.element(id("i1")).references("parts").add(id("i0"));
        overlay.element(id("lib")).references("items").remove(id("i0"));
        assertTrue(overlay.closesContainmentCycle(id("i1"), id("i0")));
        assertFalse(new OverlayProject(plain).closesContainmentCycle(id("i1"), id("i0")),
                "a base that knows no containment answers no, as the neutral model does");
    }

    private static List<ModelElementId> list(Iterable<ModelElementId> ids) {
        List<ModelElementId> out = new java.util.ArrayList<>();
        ids.forEach(out::add);
        return out;
    }

    /** A project that forwards everything, for overriding one answer. */
    private static class Delegating implements Project {
        private final Project d;

        Delegating(Project d) {
            this.d = d;
        }

        public boolean contains(ModelElementId id) { return d.contains(id); }
        public ModelElement element(ModelElementId id) { return d.element(id); }
        public ModelElement elementForReading(ModelElementId id) { return d.elementForReading(id); }
        public void addElement(ModelElement element) { d.addElement(element); }
        public void removeElement(ModelElementId id) { d.removeElement(id); }
        public Iterable<ModelElementId> elementIds() { return d.elementIds(); }
        public long structuralVersion() { return d.structuralVersion(); }
        public Project copy() { return d.copy(); }
    }
}
