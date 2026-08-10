package com.humanfactor.emf.repository.clientkit.history;

import java.util.List;
import org.junit.jupiter.api.Test;

import static com.humanfactor.emf.repository.clientkit.history.HistoryFixtures.composite;
import static com.humanfactor.emf.repository.clientkit.history.HistoryFixtures.entry;
import static com.humanfactor.emf.repository.clientkit.history.HistoryFixtures.leaf;
import static com.humanfactor.emf.repository.clientkit.history.HistoryFixtures.v;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Headless coverage of {@link HistoryModel} (drill-down {@code vellum-rcp-history-browser.md}). */
class HistoryModelTest {

    @Test
    void refreshMarksHeadAndBaseAndFires() {
        FakeHistoryGateway gateway = new FakeHistoryGateway();
        gateway.entries = List.of(
                entry("v1", "trunk", null),
                entry("v2", "trunk", "v1"),
                entry("v3", "trunk", "v2"));
        gateway.head = v("v3");
        HistoryModel model = new HistoryModel(gateway, "P", "trunk", v("v2")); // local base = v2

        int[] fired = {0};
        model.addChangeListener(() -> fired[0]++);
        model.refresh();

        assertEquals(3, model.rows().size());
        assertTrue(row(model, "v3").isHead());
        assertFalse(row(model, "v3").isBase());
        assertTrue(row(model, "v2").isBase());
        assertFalse(row(model, "v2").isHead());
        assertEquals(1, fired[0]);
    }

    @Test
    void lanesAreAssignedPerBranch() {
        FakeHistoryGateway gateway = new FakeHistoryGateway();
        gateway.entries = List.of(
                entry("v1", "trunk", null),
                entry("v2", "trunk", "v1"),
                entry("v3", "feature", "v2"));
        gateway.head = v("v3");
        HistoryModel model = new HistoryModel(gateway, "P", "trunk", null);
        model.refresh();

        assertEquals(0, row(model, "v1").lane());
        assertEquals(0, row(model, "v2").lane());
        assertEquals(1, row(model, "v3").lane(), "a distinct branch gets its own lane");
    }

    @Test
    void compareReturnsDiffWithCounts() {
        FakeHistoryGateway gateway = new FakeHistoryGateway();
        gateway.changes = List.of(leaf("a"), composite(leaf("b"), leaf("c")));
        HistoryModel model = new HistoryModel(gateway, "P", "trunk", null);

        VersionDiff diff = model.compare(v("v1"), v("v3"));

        assertEquals(v("v1"), diff.from());
        assertEquals(v("v3"), diff.to());
        assertEquals(2, diff.compositeCount());
        assertEquals(3, diff.overallCount());
    }

    @Test
    void branchesDelegate() {
        FakeHistoryGateway gateway = new FakeHistoryGateway();
        gateway.branches = List.of("trunk", "feature");
        HistoryModel model = new HistoryModel(gateway, "P", "trunk", null);
        assertEquals(List.of("trunk", "feature"), model.branches());
    }

    @Test
    void rowsEmptyBeforeRefresh() {
        HistoryModel model = new HistoryModel(new FakeHistoryGateway(), "P", "trunk", null);
        assertTrue(model.rows().isEmpty());
    }

    private static HistoryRow row(HistoryModel model, String id) {
        return model.rows().stream()
                .filter(r -> r.entry().id().equals(v(id)))
                .findFirst()
                .orElseThrow();
    }
}
