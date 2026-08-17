package com.humanfactor.emf.repository.clientkit.history;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.history.HistoryGraphLayout.EdgeKind;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The all-branches mode of {@link HistoryModel}: it aggregates every branch's history into one DAG, lanes it per
 * branch, and orders it newest-first — the data the History Browser's version graph renders. Verified over a fake
 * two-branch history (trunk with a {@code feature} branch that merges back), including that the aggregated rows feed
 * {@link HistoryGraphLayout} a two-lane graph with a merge edge.
 */
class HistoryModelGraphTest {

    private static VersionId id(String v) {
        return VersionId.of(v);
    }

    /** A fake gateway: trunk = v0→v1→v2→v3(merge of vf); feature = v1→vf. Server history() walks previous only. */
    private static final class TwoBranchGateway implements HistoryGateway {
        HistoryEntry v0 = entry("v0", "trunk", null, null);
        HistoryEntry v1 = entry("v1", "trunk", "v0", null);
        HistoryEntry v2 = entry("v2", "trunk", "v1", null);
        HistoryEntry vf = entry("vf", "feature", "v1", null);
        HistoryEntry v3 = entry("v3", "trunk", "v2", "vf"); // the merge commit on trunk

        @Override
        public List<HistoryEntry> history(String projectId, String branch) {
            // Newest-first linear ancestry via previous(), as the server returns per branch.
            return "feature".equals(branch) ? List.of(vf, v1, v0) : List.of(v3, v2, v1, v0);
        }

        @Override
        public List<String> branches(String projectId) {
            return List.of("trunk", "feature");
        }

        @Override
        public VersionId headOf(String projectId, String branch) {
            return "feature".equals(branch) ? id("vf") : id("v3");
        }

        @Override
        public List<AbstractOperation> changesBetween(String projectId, VersionId from, VersionId to) {
            return List.of();
        }

        @Override
        public void tag(String projectId, VersionId version, String name) {
        }

        @Override
        public boolean removeTag(String projectId, String name) {
            return false;
        }

        @Override
        public Map<String, VersionId> tags(String projectId) {
            return Map.of();
        }

        private static HistoryEntry entry(String id, String branch, String previous, String mergedFrom) {
            return new HistoryEntry(id(id), branch, "alice", "msg " + id, 1, false,
                    previous == null ? null : id(previous), mergedFrom == null ? null : id(mergedFrom), List.of());
        }
    }

    @Test
    void aggregatesEveryBranchIntoOneNewestFirstGraph() {
        HistoryModel model = new HistoryModel(new TwoBranchGateway(), "p", "trunk", null, /* allBranches */ true);
        model.refresh();
        List<HistoryRow> rows = model.rows();

        // All five distinct versions, deduped across the two branches' overlapping ancestry.
        assertEquals(5, rows.size(), "the union of both branches, deduped");
        assertEquals(id("v3"), rows.get(0).entry().id(), "the merge tip is newest");
        assertEquals(id("v0"), rows.get(rows.size() - 1).entry().id(), "the root is oldest");

        // Every version appears before its parents (newest-first / reverse-topological).
        Map<VersionId, Integer> pos = new java.util.HashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            pos.put(rows.get(i).entry().id(), i);
        }
        for (HistoryRow row : rows) {
            HistoryEntry e = row.entry();
            if (e.previous() != null) {
                assertTrue(pos.get(e.id()) < pos.get(e.previous()), e.id() + " before its parent " + e.previous());
            }
            if (e.mergedFrom() != null) {
                assertTrue(pos.get(e.id()) < pos.get(e.mergedFrom()), e.id() + " before merge parent");
            }
        }

        // The feature commit takes its own lane; both branch heads are HEAD.
        HistoryRow feature = rows.stream().filter(r -> r.entry().id().equals(id("vf"))).findFirst().orElseThrow();
        assertTrue(feature.lane() > 0, "the feature branch is on a second lane");
        assertTrue(feature.isHead(), "each branch head is marked HEAD");

        // The aggregated rows drive a two-lane graph with a merge edge (the whole point of the wiring).
        HistoryGraphLayout layout = HistoryGraphLayout.of(rows);
        assertEquals(2, layout.laneCount(), "two branches → two lanes");
        assertTrue(layout.nodeFor(id("v3")).segments().stream()
                        .anyMatch(s -> s.kind() == EdgeKind.MERGE),
                "the merge commit draws a merge edge to the feature lane");
    }
}
