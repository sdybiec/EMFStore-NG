package com.humanfactor.emf.repository.clientkit.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class JoinMisfireLogTest {

    @Test
    void aggregatesRepeatedMisfiresOfOneFeatureIntoaSingleCountedEntry() {
        JoinMisfireLog log = new JoinMisfireLog();
        assertTrue(log.isEmpty());

        log.record("rank", 5, "nine", new ClassCastException("Integer vs String"));
        log.record("rank", 7, "ten", new ClassCastException("Integer vs String"));

        List<JoinMisfireLog.Entry> entries = log.entries();
        assertEquals(1, entries.size());
        JoinMisfireLog.Entry rank = entries.get(0);
        assertEquals("rank", rank.feature());
        assertEquals(2, rank.occurrences());
        assertEquals("Integer", rank.localType());
        assertEquals("String", rank.incomingType());     // types, not values — nothing sensitive retained
        assertTrue(rank.cause().startsWith("ClassCastException"));
    }

    @Test
    void keepsDistinctFeaturesSeparateInFirstSeenOrder() {
        JoinMisfireLog log = new JoinMisfireLog();
        log.record("rank", 1, "x", new ClassCastException());
        log.record("weight", null, 2.0, new NullPointerException());

        List<JoinMisfireLog.Entry> entries = log.entries();
        assertEquals(List.of("rank", "weight"), entries.stream().map(JoinMisfireLog.Entry::feature).toList());
        assertEquals("null", entries.get(1).localType());  // null-safe type rendering
        assertEquals("Double", entries.get(1).incomingType());
    }

    @Test
    void clearForgetsEverything() {
        JoinMisfireLog log = new JoinMisfireLog();
        log.record("rank", 1, "x", new ClassCastException());
        log.clear();
        assertTrue(log.isEmpty());
        assertTrue(log.entries().isEmpty());
    }
}
