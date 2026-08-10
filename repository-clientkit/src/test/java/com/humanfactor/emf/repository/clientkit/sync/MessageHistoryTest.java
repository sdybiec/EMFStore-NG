package com.humanfactor.emf.repository.clientkit.sync;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The Previous-messages MRU (drill-down {@code vellum-rcp-commit-update-dialogs.md} §6). */
class MessageHistoryTest {

    @Test
    void mostRecentFirst() {
        MessageHistory history = new MessageHistory();
        history.record("a");
        history.record("b");
        history.record("c");
        assertEquals(List.of("c", "b", "a"), history.recent());
    }

    @Test
    void repeatMovesToFrontWithoutDuplicating() {
        MessageHistory history = new MessageHistory();
        history.record("a");
        history.record("b");
        history.record("a");
        assertEquals(List.of("a", "b"), history.recent());
    }

    @Test
    void boundedToMax() {
        MessageHistory history = new MessageHistory(2);
        history.record("a");
        history.record("b");
        history.record("c");
        assertEquals(List.of("c", "b"), history.recent());
    }

    @Test
    void blankIgnored() {
        MessageHistory history = new MessageHistory();
        history.record("  ");
        history.record(null);
        assertEquals(List.of(), history.recent());
    }
}
