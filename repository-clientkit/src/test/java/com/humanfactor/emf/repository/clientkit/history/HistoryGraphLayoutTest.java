package com.humanfactor.emf.repository.clientkit.history;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.history.HistoryGraphLayout.EdgeKind;
import com.humanfactor.emf.repository.clientkit.history.HistoryGraphLayout.GraphNode;
import com.humanfactor.emf.repository.clientkit.history.HistoryGraphLayout.Pos;
import com.humanfactor.emf.repository.clientkit.history.HistoryGraphLayout.Segment;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The pure version-graph layout (history-browser tree Phase 2): lanes, HEAD/BASE/root/merge flags, and the parent/merge line segments. */
class HistoryGraphLayoutTest {

    private static VersionId id(String v) {
        return VersionId.of(v);
    }

    /** A row on the given lane whose version has the given parent/merge links. */
    private static HistoryRow row(String id, int lane, String previous, String mergedFrom, HistoryMarker... markers) {
        HistoryEntry entry = new HistoryEntry(id(id), "trunk", "alice", "msg " + id, 1, false,
                previous == null ? null : id(previous), mergedFrom == null ? null : id(mergedFrom), List.of());
        return new HistoryRow(entry, Set.of(markers), lane);
    }

    @Test
    void aLinearHistoryIsOneLaneOfConnectedDots() {
        // Newest first: v2 -> v1 -> v0 (root), all on lane 0.
        List<HistoryRow> rows = List.of(
                row("v2", 0, "v1", null, HistoryMarker.HEAD),
                row("v1", 0, "v0", null),
                row("v0", 0, null, null));
        HistoryGraphLayout layout = HistoryGraphLayout.of(rows);

        assertEquals(1, layout.laneCount(), "a linear history uses a single lane");
        assertTrue(layout.nodeFor(id("v2")).head());
        assertTrue(layout.nodeFor(id("v0")).root());

        // The middle version links up to its child (v2) and down to its parent (v0) in lane 0.
        List<Segment> mid = layout.nodeFor(id("v1")).segments();
        assertTrue(mid.contains(new Segment(0, Pos.TOP, 0, Pos.MID, 0, EdgeKind.PARENT)), "arrives from v2 above");
        assertTrue(mid.contains(new Segment(0, Pos.MID, 0, Pos.BOTTOM, 0, EdgeKind.PARENT)), "descends to v0 below");
    }

    @Test
    void aBranchThatMergesBackGetsASecondLaneAndAMergeSegment() {
        // Newest first: v3 (trunk, merge of the April branch), v2 (April), v1 (trunk), v0 (root).
        //   v3.previous = v1 (trunk), v3.mergedFrom = v2 (April, lane 1); v2.previous = v1.
        List<HistoryRow> rows = List.of(
                row("v3", 0, "v1", "v2", HistoryMarker.HEAD),
                row("v2", 1, "v1", null),
                row("v1", 0, "v0", null),
                row("v0", 0, null, null));
        HistoryGraphLayout layout = HistoryGraphLayout.of(rows);

        assertEquals(2, layout.laneCount(), "the branch occupies a second lane");
        assertEquals(1, layout.nodeFor(id("v2")).lane(), "the April commit sits in lane 1");

        GraphNode merge = layout.nodeFor(id("v3"));
        assertTrue(merge.merge(), "v3 is a merge (it has a second parent)");
        assertTrue(merge.segments().stream()
                        .anyMatch(s -> s.kind() == EdgeKind.MERGE && s.toLane() == 1),
                "the merge commit draws a line across to the April lane");
        assertTrue(merge.segments().stream().anyMatch(s -> s.kind() == EdgeKind.PARENT && s.toLane() == 0),
                "and still descends to its trunk parent");
        assertFalse(layout.nodeFor(id("v0")).merge());
    }

    @Test
    void anEdgeToAnUnloadedParentIsSkipped() {
        // A single row whose parent is not in the displayed set (e.g. an older page): no dangling segment.
        List<HistoryRow> rows = List.of(row("v9", 0, "v8-not-loaded", null));
        HistoryGraphLayout layout = HistoryGraphLayout.of(rows);
        assertTrue(layout.nodeFor(id("v9")).segments().isEmpty(), "no segment to a parent that is not displayed");
    }
}
