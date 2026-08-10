package com.humanfactor.emf.repository.clientkit.history;

import org.junit.jupiter.api.Test;

import static com.humanfactor.emf.repository.clientkit.history.HistoryFixtures.entry;
import static com.humanfactor.emf.repository.clientkit.history.HistoryFixtures.merge;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link HistoryEntry} topology helpers (drill-down {@code vellum-rcp-history-browser.md}). */
class HistoryEntryTest {

    @Test
    void rootHasNoParent() {
        assertTrue(entry("v1", "trunk", null).isRoot());
        assertFalse(entry("v2", "trunk", "v1").isRoot());
    }

    @Test
    void mergeHasSecondParent() {
        HistoryEntry m = merge("v4", "trunk", "v3", "f2");
        assertTrue(m.isMerge());
        assertFalse(entry("v2", "trunk", "v1").isMerge());
    }

    @Test
    void tagsAreExposed() {
        HistoryEntry tagged = merge("v4", "trunk", "v3", "f2", "release-1.0");
        assertTrue(tagged.isTagged());
        assertEquals(java.util.List.of("release-1.0"), tagged.tags());
        assertFalse(entry("v2", "trunk", "v1").isTagged());
    }
}
