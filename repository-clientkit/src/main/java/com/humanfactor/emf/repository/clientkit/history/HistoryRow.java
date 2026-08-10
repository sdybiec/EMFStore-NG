package com.humanfactor.emf.repository.clientkit.history;

import java.util.Set;

/**
 * A rendered row of the History Browser (drill-down {@code vellum-rcp-history-browser.md}): a {@link HistoryEntry}
 * with its markers (HEAD/BASE) and the lane it sits in (one lane per branch, for the version graph).
 *
 * @param entry   the version this row shows
 * @param markers HEAD/BASE markers on this row
 * @param lane    the graph lane index (stable per branch)
 */
public record HistoryRow(HistoryEntry entry, Set<HistoryMarker> markers, int lane) {

    public HistoryRow {
        markers = Set.copyOf(markers);
    }

    public boolean isHead() {
        return markers.contains(HistoryMarker.HEAD);
    }

    public boolean isBase() {
        return markers.contains(HistoryMarker.BASE);
    }
}
