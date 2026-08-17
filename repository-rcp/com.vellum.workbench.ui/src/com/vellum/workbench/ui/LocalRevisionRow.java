package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;

/**
 * The synthetic <i>Local revision</i> row at the top of the tree-based History Browser (Phase 3 of drill-down
 * {@code vellum-rcp-history-browser-tree.md}): the bound project's <b>uncommitted</b> pending operations, shown above
 * the committed versions. It is deliberately <em>not</em> a {@code HistoryRow} — it has no server version — so the
 * version-only enablements (Compare, Tag, Open Version) stay disabled on it, and it expands into the pending change
 * set the same way a version expands into its change package.
 */
final class LocalRevisionRow {

    private final List<AbstractOperation> pending;

    LocalRevisionRow(List<AbstractOperation> pending) {
        this.pending = List.copyOf(pending);
    }

    List<AbstractOperation> pending() {
        return pending;
    }
}
