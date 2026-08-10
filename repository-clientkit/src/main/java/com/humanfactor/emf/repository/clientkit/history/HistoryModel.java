package com.humanfactor.emf.repository.clientkit.history;

import com.humanfactor.emf.repository.version.VersionId;
import java.util.ArrayList;
import java.util.EnumSet;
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
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    private List<HistoryRow> rows = List.of();

    public HistoryModel(HistoryGateway gateway, String projectId, String branch, VersionId baseVersion) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.projectId = Objects.requireNonNull(projectId, "projectId");
        this.branch = Objects.requireNonNull(branch, "branch");
        this.baseVersion = baseVersion;
    }

    /** The rendered rows in history order (empty until {@link #refresh()}). */
    public List<HistoryRow> rows() {
        return rows;
    }

    public List<String> branches() {
        return gateway.branches(projectId);
    }

    /** Reload the branch history and rebuild rows with markers and lanes. */
    public void refresh() {
        List<HistoryEntry> entries = gateway.history(projectId, branch);
        VersionId head = gateway.headOf(projectId, branch);
        Map<String, Integer> laneByBranch = new LinkedHashMap<>();

        List<HistoryRow> built = new ArrayList<>(entries.size());
        for (HistoryEntry entry : entries) {
            Set<HistoryMarker> markers = EnumSet.noneOf(HistoryMarker.class);
            if (entry.id().equals(head)) {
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

    /** Compare two versions — the operations transforming {@code from} into {@code to} (Compare/Diff). */
    public VersionDiff compare(VersionId from, VersionId to) {
        return new VersionDiff(from, to, gateway.changesBetween(projectId, from, to));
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
