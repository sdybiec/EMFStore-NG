package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;

/**
 * A read-only preview of the incoming change package before an update (drill-down
 * {@code vellum-rcp-commit-update-dialogs.md} §4). Mirrors what {@code update()} will apply: the operations
 * spanning {@code base → head} (canonized) plus the number of versions crossed. Advisory only — {@code update()}
 * re-fetches head and is authoritative.
 *
 * @param base         the local base version
 * @param head         the server head at preview time
 * @param incoming     the canonized incoming operations (roots)
 * @param versionCount the number of versions between base and head
 */
public record UpdatePreview(VersionId base, VersionId head, List<AbstractOperation> incoming, int versionCount) {

    public UpdatePreview {
        incoming = List.copyOf(incoming);
    }

    /** Already up to date — nothing to apply. */
    public boolean isUpToDate() {
        return incoming.isEmpty();
    }

    public int compositeCount() {
        return OperationCounts.composite(incoming);
    }

    public int overallCount() {
        return OperationCounts.overall(incoming);
    }

    /** An empty, up-to-date preview at {@code base}. */
    public static UpdatePreview upToDate(VersionId base) {
        return new UpdatePreview(base, base, List.of(), 0);
    }
}
