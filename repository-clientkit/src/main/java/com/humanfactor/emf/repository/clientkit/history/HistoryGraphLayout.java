package com.humanfactor.emf.repository.clientkit.history;

import com.humanfactor.emf.repository.version.VersionId;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * The version-graph layout for the tree-based History Browser (Phase 2 of drill-down
 * {@code vellum-rcp-history-browser-tree.md}): a <b>pure, SWT-free</b> reduction of the displayed
 * {@link HistoryRow}s into per-row graph geometry that the RCP owner-draw painter renders verbatim. Keeping the
 * geometry here (rather than inside the paint callbacks, the way the EGit-derived EMFStore renderer does) makes it
 * unit-testable without a display.
 *
 * <p>Each version sits in its {@linkplain HistoryRow#lane() lane} (one per branch). A row's {@link GraphNode} carries
 * its dot's lane and HEAD/BASE/root/merge flags, plus the {@link Segment line segments} crossing that row's cell —
 * decomposed from the {@code previous} (parent) and {@code mergedFrom} (merge) edges so every row draws independently:
 * an edge leaves its child's dot at the cell mid, runs as a full vertical through the intervening rows in the parent's
 * lane, and arrives at the parent's dot. The decomposition works whether the newest version is displayed first or
 * last (parent above or below the child).
 */
public final class HistoryGraphLayout {

    /** A vertical position within a row's cell: its top edge, its middle (where the dot sits), or its bottom edge. */
    public enum Pos {
        TOP, MID, BOTTOM
    }

    /** Whether a segment is part of the primary ({@code previous}) history line or a cross-branch merge line. */
    public enum EdgeKind {
        PARENT, MERGE
    }

    /** One line to draw in a row's graph cell, in lane coordinates; the painter maps lanes/positions to pixels. */
    public record Segment(int fromLane, Pos fromPos, int toLane, Pos toPos, int colorLane, EdgeKind kind) {
    }

    /** A version's node: its dot lane, its markers, and the segments crossing its row. */
    public record GraphNode(VersionId id, int lane, boolean head, boolean base, boolean root, boolean merge,
                            List<Segment> segments) {
    }

    private final List<GraphNode> nodes;
    private final Map<VersionId, GraphNode> byId;
    private final int laneCount;

    private HistoryGraphLayout(List<GraphNode> nodes, Map<VersionId, GraphNode> byId, int laneCount) {
        this.nodes = List.copyOf(nodes);
        this.byId = byId;
        this.laneCount = laneCount;
    }

    /** The nodes in display (row) order. */
    public List<GraphNode> nodes() {
        return nodes;
    }

    /** The node for a version, or {@code null} if it is not in the displayed set. */
    public GraphNode nodeFor(VersionId id) {
        return byId.get(id);
    }

    /** The number of lanes in use — the width the graph column needs. */
    public int laneCount() {
        return laneCount;
    }

    /** Builds the layout from the rows in the order they are displayed. */
    public static HistoryGraphLayout of(List<HistoryRow> rows) {
        int n = rows.size();
        Map<VersionId, int[]> index = new HashMap<>(); // version id -> {rowIndex, lane}
        int maxLane = 0;
        for (int r = 0; r < n; r++) {
            HistoryRow row = rows.get(r);
            index.put(row.entry().id(), new int[] {r, row.lane()});
            maxLane = Math.max(maxLane, row.lane());
        }

        List<LinkedHashSet<Segment>> perRow = new ArrayList<>(n);
        for (int r = 0; r < n; r++) {
            perRow.add(new LinkedHashSet<>());
        }

        for (int rc = 0; rc < n; rc++) {
            HistoryEntry v = rows.get(rc).entry();
            int laneChild = rows.get(rc).lane();
            addEdge(perRow, index, rc, laneChild, v.previous(), EdgeKind.PARENT);
            addEdge(perRow, index, rc, laneChild, v.mergedFrom(), EdgeKind.MERGE);
        }

        List<GraphNode> nodes = new ArrayList<>(n);
        Map<VersionId, GraphNode> byId = new HashMap<>();
        for (int r = 0; r < n; r++) {
            HistoryRow row = rows.get(r);
            GraphNode node = new GraphNode(row.entry().id(), row.lane(), row.isHead(), row.isBase(),
                    row.entry().isRoot(), row.entry().isMerge(), List.copyOf(perRow.get(r)));
            nodes.add(node);
            byId.put(node.id(), node);
        }
        return new HistoryGraphLayout(nodes, byId, n == 0 ? 0 : maxLane + 1);
    }

    /** Decomposes the child→parent edge into the per-row segments (child dot → verticals → parent dot). */
    private static void addEdge(List<LinkedHashSet<Segment>> perRow, Map<VersionId, int[]> index,
                                int rc, int laneChild, VersionId parentId, EdgeKind kind) {
        if (parentId == null) {
            return;
        }
        int[] parent = index.get(parentId);
        if (parent == null) {
            return; // the parent is outside the displayed set (e.g. an older page) — nothing to connect to
        }
        int rp = parent[0];
        int laneParent = parent[1];
        if (rp == rc) {
            return; // defensive: a version cannot be its own parent
        }
        int step = rp > rc ? 1 : -1;
        Pos childOut = rp > rc ? Pos.BOTTOM : Pos.TOP;  // toward the parent's side of the child cell
        Pos parentIn = rp > rc ? Pos.TOP : Pos.BOTTOM;  // the parent cell edge the line arrives on

        // Child row: leave the dot toward the parent's lane at the cell edge facing the parent.
        perRow.get(rc).add(new Segment(laneChild, Pos.MID, laneParent, childOut, laneParent, kind));
        // Intervening rows: a full vertical in the parent's lane.
        for (int k = rc + step; k != rp; k += step) {
            perRow.get(k).add(new Segment(laneParent, Pos.TOP, laneParent, Pos.BOTTOM, laneParent, kind));
        }
        // Parent row: arrive at the parent's dot from the child's side.
        perRow.get(rp).add(new Segment(laneParent, parentIn, laneParent, Pos.MID, laneParent, kind));
    }
}
