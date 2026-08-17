package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.history.HistoryRow;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.changetree.ChangeNodes;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.jface.viewers.ILazyTreeContentProvider;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.jface.viewers.Viewer;

/**
 * Lazy (virtual) content for the tree-based History Browser (Phase 1 of drill-down
 * {@code vellum-rcp-history-browser-tree.md}): the roots are the {@link HistoryRow}s the {@code HistoryModel}
 * produced, and each version row expands into its own change package — the operations that produced it — reusing the
 * commit/update tree's {@linkplain ChangeNodes operation subtree}. A version's operations are fetched <em>only when
 * the row is expanded</em> (through the {@link OperationSource}, i.e. {@code HistoryModel.compareSingle}) and cached,
 * so opening the browser costs no per-version change-set calls.
 *
 * <p>The collapsed expander is drawn from the version summary's own operation count ({@code entry().operations()}) —
 * a cheap estimate that needs no fetch. That raw count can differ from the fetched, {@code Canonization}-reduced list
 * (an inert edit drops out), so on expansion the authoritative count is recomputed from the fetched list and the
 * child count is corrected; the only visible effect of a mismatch is an expander that resolves to fewer (or zero)
 * rows once opened.
 */
final class HistoryTreeContentProvider implements ILazyTreeContentProvider {

    /** Supplies a version's own change set — the operations to show under its row. Implemented over the kit model. */
    interface OperationSource {
        List<AbstractOperation> operationsOf(VersionId version);
    }

    private final OperationSource source;
    private final Map<VersionId, List<AbstractOperation>> cache = new HashMap<>();
    private TreeViewer viewer;

    HistoryTreeContentProvider(OperationSource source) {
        this.source = source;
    }

    @Override
    public void inputChanged(Viewer newViewer, Object oldInput, Object newInput) {
        this.viewer = (TreeViewer) newViewer;
        cache.clear(); // a fresh project or element scope: drop any previously fetched change sets
    }

    @Override
    public void updateChildCount(Object element, int currentChildCount) {
        // Authoritative: called for the input and for a node being expanded — so a version's fetch happens here,
        // on expand, not for every visible collapsed row.
        int count = authoritativeChildCount(element);
        if (count != currentChildCount) {
            viewer.setChildCount(element, count);
        }
    }

    @Override
    public void updateElement(Object parent, int index) {
        Object child = childAt(parent, index);
        if (child == null) {
            return;
        }
        viewer.replace(parent, index, child);
        // Cheap estimate so the collapsed row shows an expander without fetching; corrected on actual expansion.
        viewer.setChildCount(child, estimatedChildCount(child));
    }

    @Override
    public Object getParent(Object element) {
        return null; // navigation-by-parent (reveal/select) is unused
    }

    /** May fetch a version's change set — only ever asked for the input list or a node the user is expanding. */
    private int authoritativeChildCount(Object node) {
        if (node instanceof HistoryRow row) {
            return operations(row).size();
        }
        if (node instanceof LocalRevisionRow local) {
            return local.pending().size();
        }
        if (node instanceof List<?> list) {
            return list.size();
        }
        return ChangeNodes.childCount(node);
    }

    /** Never fetches: the version's summary op count for the collapsed expander, else the cheap subtree count. */
    private int estimatedChildCount(Object node) {
        if (node instanceof HistoryRow row) {
            return row.entry().operations();
        }
        if (node instanceof LocalRevisionRow local) {
            return local.pending().size();
        }
        if (node instanceof List<?> list) {
            return list.size();
        }
        return ChangeNodes.childCount(node);
    }

    private Object childAt(Object parent, int index) {
        if (parent instanceof List<?> list) {
            return index >= 0 && index < list.size() ? list.get(index) : null;
        }
        if (parent instanceof HistoryRow row) {
            List<AbstractOperation> ops = operations(row);
            return index >= 0 && index < ops.size() ? ops.get(index) : null;
        }
        if (parent instanceof LocalRevisionRow local) {
            List<AbstractOperation> ops = local.pending();
            return index >= 0 && index < ops.size() ? ops.get(index) : null;
        }
        return ChangeNodes.childAt(parent, index);
    }

    /** The version's operations, fetched once on first expansion and cached; a failed fetch yields no children. */
    private List<AbstractOperation> operations(HistoryRow row) {
        return cache.computeIfAbsent(row.entry().id(), id -> {
            try {
                return List.copyOf(source.operationsOf(id));
            } catch (RuntimeException failed) {
                return List.of(); // no server history, or a transient fetch failure — show the version with no changes
            }
        });
    }
}
