package com.humanfactor.emf.repository.clientkit.history;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Backs the History Browser (drill-down {@code vellum-rcp-history-browser.md}). Lists a branch's versions through
 * the {@link HistoryGateway}, marks the branch HEAD and the local BASE, assigns a graph lane per branch, and
 * compares any two versions. SWT-free and headless-testable.
 *
 * @see HistoryRow
 * @see VersionDiff
 */
public final class HistoryModel {

    private final HistoryGateway gateway;
    private final String projectId;
    private final String branch;
    private final VersionId baseVersion; // the local ProjectSpace base; null when not checked out
    private final boolean allBranches;    // when true, aggregate every branch into one DAG (the version graph)
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    private List<HistoryRow> rows = List.of();

    /** A single branch's linear history (the default). */
    public HistoryModel(HistoryGateway gateway, String projectId, String branch, VersionId baseVersion) {
        this(gateway, projectId, branch, baseVersion, false);
    }

    /**
     * @param allBranches when {@code true}, the model aggregates <em>every</em> branch into one graph — the full
     *     version DAG with a lane per branch and the {@code mergedFrom} merge edges — instead of just {@code branch}'s
     *     linear ancestry. This is what the History Browser's version graph renders.
     */
    public HistoryModel(HistoryGateway gateway, String projectId, String branch, VersionId baseVersion,
                        boolean allBranches) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.projectId = Objects.requireNonNull(projectId, "projectId");
        this.branch = Objects.requireNonNull(branch, "branch");
        this.baseVersion = baseVersion;
        this.allBranches = allBranches;
    }

    /** The rendered rows in history order (empty until {@link #refresh()}). */
    public List<HistoryRow> rows() {
        return rows;
    }

    public List<String> branches() {
        return gateway.branches(projectId);
    }

    /** Attach {@code name} as a tag to {@code version}, then reload so the Tags column reflects it. */
    public void tagVersion(VersionId version, String name) {
        gateway.tag(projectId, version, name);
        refresh();
    }

    /** Remove the named tag, then reload. Returns whether it existed. */
    public boolean removeTag(String name) {
        boolean removed = gateway.removeTag(projectId, name);
        refresh();
        return removed;
    }

    /** The project's tags as {@code name → version}. */
    public Map<String, VersionId> tags() {
        return gateway.tags(projectId);
    }

    /** Reload the history and rebuild rows with markers and lanes (one branch, or the whole graph). */
    public void refresh() {
        List<HistoryEntry> entries;
        Set<VersionId> heads = new HashSet<>();
        if (allBranches) {
            // The full DAG: union every branch's linear history (each dedups by id), ordered newest-first.
            Map<VersionId, HistoryEntry> byId = new LinkedHashMap<>();
            for (String b : gateway.branches(projectId)) {
                for (HistoryEntry e : gateway.history(projectId, b)) {
                    byId.putIfAbsent(e.id(), e);
                }
                VersionId h = gateway.headOf(projectId, b);
                if (h != null) {
                    heads.add(h);
                }
            }
            entries = newestFirst(byId);
        } else {
            entries = gateway.history(projectId, branch);
            VersionId head = gateway.headOf(projectId, branch);
            if (head != null) {
                heads.add(head);
            }
        }

        Map<String, Integer> laneByBranch = new LinkedHashMap<>();
        List<HistoryRow> built = new ArrayList<>(entries.size());
        for (HistoryEntry entry : entries) {
            Set<HistoryMarker> markers = EnumSet.noneOf(HistoryMarker.class);
            if (heads.contains(entry.id())) {
                markers.add(HistoryMarker.HEAD);
            }
            if (entry.id().equals(baseVersion)) {
                markers.add(HistoryMarker.BASE);
            }
            int lane = laneByBranch.computeIfAbsent(entry.branch(), b -> laneByBranch.size());
            built.add(new HistoryRow(entry, markers, lane));
        }
        rows = List.copyOf(built);
        fire();
    }

    /**
     * Orders the aggregated versions newest-first — every version before its parents ({@code previous}/{@code
     * mergedFrom}) — by a stable reverse-topological sort over the loaded set. Uses only the parent links (the wire
     * summary carries no timestamp), so tips come first and roots last, which is how the graph reads top-to-bottom.
     */
    private static List<HistoryEntry> newestFirst(Map<VersionId, HistoryEntry> byId) {
        Map<VersionId, Integer> childrenRemaining = new HashMap<>();
        for (VersionId id : byId.keySet()) {
            childrenRemaining.put(id, 0);
        }
        for (HistoryEntry e : byId.values()) {
            for (VersionId parent : parents(e)) {
                childrenRemaining.computeIfPresent(parent, (k, v) -> v + 1);
            }
        }
        // Tips (nothing in the set names them as a parent) first, in stable insertion order.
        Deque<VersionId> ready = new ArrayDeque<>();
        for (VersionId id : byId.keySet()) {
            if (childrenRemaining.get(id) == 0) {
                ready.add(id);
            }
        }
        List<HistoryEntry> ordered = new ArrayList<>(byId.size());
        Set<VersionId> emitted = new HashSet<>();
        while (!ready.isEmpty()) {
            VersionId id = ready.poll();
            HistoryEntry e = byId.get(id);
            ordered.add(e);
            emitted.add(id);
            for (VersionId parent : parents(e)) {
                if (childrenRemaining.containsKey(parent) && childrenRemaining.merge(parent, -1, Integer::sum) == 0) {
                    ready.add(parent);
                }
            }
        }
        // Defensive: a malformed graph (a cycle) leaves some unemitted — append them in insertion order.
        for (HistoryEntry e : byId.values()) {
            if (!emitted.contains(e.id())) {
                ordered.add(e);
            }
        }
        return ordered;
    }

    private static List<VersionId> parents(HistoryEntry entry) {
        List<VersionId> parents = new ArrayList<>(2);
        if (entry.previous() != null) {
            parents.add(entry.previous());
        }
        if (entry.mergedFrom() != null) {
            parents.add(entry.mergedFrom());
        }
        return parents;
    }

    /** Compare two versions — the operations transforming {@code from} into {@code to} (Compare/Diff). */
    public VersionDiff compare(VersionId from, VersionId to) {
        return new VersionDiff(from, to, gateway.changesBetween(projectId, from, to));
    }

    /**
     * Compare a single version against its parent — that version's own change set
     * ({@code getChanges(previous, id)}; drill-down §7). For the root ({@code previous == null}) this is the change
     * set that produced the initial version.
     */
    public VersionDiff compareSingle(VersionId id) {
        return compare(parentOf(id), id);
    }

    /**
     * Compare a range of two versions, ordering them older→newer by ancestry among the loaded rows so the diff reads
     * forward regardless of the order the user picked them (drill-down §7). When neither is an ancestor of the other
     * (a cross-branch pair, §13) the two are compared as given — the renderer is topology-agnostic.
     */
    public VersionDiff compareRange(VersionId a, VersionId b) {
        if (isAncestor(a, b)) {
            return compare(a, b);
        }
        if (isAncestor(b, a)) {
            return compare(b, a);
        }
        return compare(a, b);
    }

    /** The parent of a loaded version (its {@code previous}), or {@code null} for the root or an unknown id. */
    private VersionId parentOf(VersionId id) {
        return rows.stream()
                .filter(row -> row.entry().id().equals(id))
                .findFirst()
                .map(row -> row.entry().previous())
                .orElse(null);
    }

    /** True if {@code ancestor} is reachable from {@code descendant} by walking parent links among the loaded rows. */
    private boolean isAncestor(VersionId ancestor, VersionId descendant) {
        for (VersionId cursor = parentOf(descendant); cursor != null; cursor = parentOf(cursor)) {
            if (cursor.equals(ancestor)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The loaded rows whose own change set involves {@code element} — element-scoped history (drill-down §8, the
     * client-side tier): "every commit that touched E". Each version's own change set ({@code getChanges(previous,
     * id)}) is fetched and kept when any of its operations involves the element (its primary element, a referenced
     * element, or any sub-operation's — {@link AbstractOperation#involvedModelElements()}). Preserves history order.
     * O(history) fetches; the scale path is the CQRS projection behind the same view.
     */
    public List<HistoryRow> rowsInvolving(ModelElementId element) {
        Objects.requireNonNull(element, "element");
        List<HistoryRow> involved = new ArrayList<>();
        for (HistoryRow row : rows) {
            if (touches(row.entry().id(), element)) {
                involved.add(row);
            }
        }
        return List.copyOf(involved);
    }

    private boolean touches(VersionId version, ModelElementId element) {
        for (AbstractOperation op : gateway.changesBetween(projectId, parentOf(version), version)) {
            if (op.involvedModelElements().contains(element)) {
                return true;
            }
        }
        return false;
    }

    public void addChangeListener(Runnable listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeChangeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private void fire() {
        for (Runnable listener : listeners) {
            listener.run();
        }
    }
}
