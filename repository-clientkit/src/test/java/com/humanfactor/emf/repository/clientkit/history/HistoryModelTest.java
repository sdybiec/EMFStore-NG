package com.humanfactor.emf.repository.clientkit.history;

import com.humanfactor.emf.repository.model.ModelElementId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static com.humanfactor.emf.repository.clientkit.history.HistoryFixtures.composite;
import static com.humanfactor.emf.repository.clientkit.history.HistoryFixtures.entry;
import static com.humanfactor.emf.repository.clientkit.history.HistoryFixtures.leaf;
import static com.humanfactor.emf.repository.clientkit.history.HistoryFixtures.v;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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
    void tagVersionAndRemoveTagGoThroughTheGatewayAndReload() {
        FakeHistoryGateway gateway = new FakeHistoryGateway();
        gateway.entries = List.of(entry("v1", "trunk", null), entry("v2", "trunk", "v1"));
        gateway.head = v("v2");
        HistoryModel model = new HistoryModel(gateway, "P", "trunk", null);
        model.refresh();

        int[] fired = {0};
        model.addChangeListener(() -> fired[0]++);

        model.tagVersion(v("v2"), "release-1.0");
        assertEquals(v("v2"), model.tags().get("release-1.0"), "the tag is recorded against the version");
        assertEquals(1, fired[0], "tagging reloads the rows");

        assertTrue(model.removeTag("release-1.0"), "removing an existing tag reports true");
        assertFalse(model.tags().containsKey("release-1.0"));
        assertFalse(model.removeTag("nope"), "removing an unknown tag reports false");
        assertEquals(3, fired[0], "each tag mutation reloads");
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
    void compareSingleIsTheVersionsOwnChangeAgainstItsParent() {
        FakeHistoryGateway gateway = new FakeHistoryGateway();
        gateway.entries = List.of(
                entry("v1", "trunk", null),
                entry("v2", "trunk", "v1"),
                entry("v3", "trunk", "v2"));
        HistoryModel model = new HistoryModel(gateway, "P", "trunk", null);
        model.refresh();

        VersionDiff diff = model.compareSingle(v("v2"));

        assertEquals(v("v1"), diff.from(), "compares against the parent");
        assertEquals(v("v2"), diff.to());
        assertEquals(v("v1"), gateway.lastFrom);
        assertEquals(v("v2"), gateway.lastTo);
    }

    @Test
    void compareSingleOnTheRootUsesNoParent() {
        FakeHistoryGateway gateway = new FakeHistoryGateway();
        gateway.entries = List.of(entry("v1", "trunk", null));
        HistoryModel model = new HistoryModel(gateway, "P", "trunk", null);
        model.refresh();

        VersionDiff diff = model.compareSingle(v("v1"));

        assertNull(diff.from(), "the root has no parent");
        assertEquals(v("v1"), diff.to());
    }

    @Test
    void compareRangeOrdersOlderToNewerRegardlessOfPickOrder() {
        FakeHistoryGateway gateway = new FakeHistoryGateway();
        gateway.entries = List.of(
                entry("v1", "trunk", null),
                entry("v2", "trunk", "v1"),
                entry("v3", "trunk", "v2"));
        HistoryModel model = new HistoryModel(gateway, "P", "trunk", null);
        model.refresh();

        // Pick the newer one first, then the older one — the range still reads v1 → v3.
        VersionDiff diff = model.compareRange(v("v3"), v("v1"));

        assertEquals(v("v1"), diff.from());
        assertEquals(v("v3"), diff.to());
        assertEquals(v("v1"), gateway.lastFrom);
        assertEquals(v("v3"), gateway.lastTo);
    }

    @Test
    void compareRangeAcrossBranchesComparesAsGiven() {
        FakeHistoryGateway gateway = new FakeHistoryGateway();
        gateway.entries = List.of(
                entry("v1", "trunk", null),
                entry("v2", "trunk", "v1"),
                entry("v3", "feature", "v1")); // sibling of v2, neither is an ancestor of the other
        HistoryModel model = new HistoryModel(gateway, "P", "trunk", null);
        model.refresh();

        VersionDiff diff = model.compareRange(v("v2"), v("v3"));

        assertEquals(v("v2"), diff.from(), "no ancestry → compared in the order given");
        assertEquals(v("v3"), diff.to());
    }

    @Test
    void rowsInvolvingKeepsOnlyVersionsThatTouchTheElement() {
        FakeHistoryGateway gateway = new FakeHistoryGateway();
        gateway.entries = List.of(
                entry("v1", "trunk", null),
                entry("v2", "trunk", "v1"),
                entry("v3", "trunk", "v2"));
        gateway.changesByTo = Map.of(
                v("v1"), List.of(leaf("A")),
                v("v2"), List.of(leaf("B")),
                v("v3"), List.of(leaf("A"), leaf("C")));
        HistoryModel model = new HistoryModel(gateway, "P", "trunk", null);
        model.refresh();

        List<HistoryRow> touchingA = model.rowsInvolving(ModelElementId.fromString("A"));

        assertEquals(List.of(v("v1"), v("v3")), touchingA.stream().map(r -> r.entry().id()).toList(),
                "only the versions whose own change set touches A, in history order");
    }

    @Test
    void rowsInvolvingIsEmptyForAnUntouchedElement() {
        FakeHistoryGateway gateway = new FakeHistoryGateway();
        gateway.entries = List.of(entry("v1", "trunk", null), entry("v2", "trunk", "v1"));
        gateway.changesByTo = Map.of(v("v1"), List.of(leaf("A")), v("v2"), List.of(leaf("B")));
        HistoryModel model = new HistoryModel(gateway, "P", "trunk", null);
        model.refresh();

        assertTrue(model.rowsInvolving(ModelElementId.fromString("Z")).isEmpty());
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
