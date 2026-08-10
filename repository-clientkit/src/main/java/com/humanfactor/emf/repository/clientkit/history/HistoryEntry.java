package com.humanfactor.emf.repository.clientkit.history;

import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;

/**
 * One version in the history graph (drill-down {@code vellum-rcp-history-browser.md}). Enriches the wire
 * {@code VersionSummary} (id, branch, author, message, operations, hasSnapshot) with the <em>topology</em> the
 * drill-down flags as the additive server extension M7 needs — {@code previous}, {@code mergedFrom}, and
 * {@code tags} — so the client can draw parent/merge edges and tag lanes without extra round-trips.
 *
 * @param id         the version id
 * @param branch     the branch this version is on
 * @param author     the commit author
 * @param message    the log message
 * @param operations number of operations in the change package
 * @param hasSnapshot whether the server holds a materialized snapshot at this version
 * @param previous   the parent version, or {@code null} for the root (topology extension)
 * @param mergedFrom the other parent when this version is a cross-branch merge, else {@code null} (topology extension)
 * @param tags       named tags on this version (topology extension)
 */
public record HistoryEntry(VersionId id, String branch, String author, String message,
                           int operations, boolean hasSnapshot,
                           VersionId previous, VersionId mergedFrom, List<String> tags) {

    public HistoryEntry {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    /** The root version has no parent. */
    public boolean isRoot() {
        return previous == null;
    }

    /** A cross-branch merge has a second parent. */
    public boolean isMerge() {
        return mergedFrom != null;
    }

    public boolean isTagged() {
        return !tags.isEmpty();
    }
}
