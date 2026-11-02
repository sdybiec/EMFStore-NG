package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.history.HistoryRow;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.actions.ViewRefresh;
import com.vellum.workbench.ui.changetree.ChangeNodes;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.jface.viewers.ILazyTreeContentProvider;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.TreeItem;
import org.eclipse.jface.viewers.Viewer;

/**
 * Lazy (virtual) content for the tree-based History Browser (Phase 1 of drill-down
 * {@code vellum-rcp-history-browser-tree.md}): the roots are the {@link HistoryRow}s the {@code HistoryModel}
 * produced, and each version row expands into its own change package — the operations that produced it — reusing the
 * commit/update tree's {@linkplain ChangeNodes operation subtree}. A version's operations are fetched <em>only when
 * the row is expanded</em> (through the {@link OperationSource}, i.e. {@code HistoryModel.compareSingle}) and cached,
 * so opening the browser costs no per-version change-set calls.
 *
 * <h2>The fetch does not happen while the tree paints</h2>
 * It used to. {@code updateChildCount} is called when a row is expanded and has to answer <em>now</em>, so the
 * change-set round trip ran on the display thread and expanding a version froze the workbench for its length —
 * the one entry on the display-thread inventory that a wrapper could not fix, because the platform demands a
 * synchronous answer.
 *
 * <p>So the answer is given immediately and is a lie for one round trip: an unfetched row reports <b>one</b>
 * child, {@link Fetching}, which renders as its own text through the label provider's {@code String.valueOf}
 * fallback. The real fetch runs through {@link ViewRefresh}, and when it lands the child count is corrected and
 * the row refreshed. Supersession is scoped <b>per version</b> rather than per control, because expanding two
 * rows must not make the second drop the first.
 *
 * <h2>What actually triggers the read, which is not what this note used to say</h2>
 * {@link #updateChildCount} is the platform's contract for "a row is being expanded", and it is where the fetch
 * belongs. It is not, on its own, where the fetch <em>happens</em>: counters in both methods over the whole
 * workbench UI suite recorded <b>19 placeholders handed to version rows and no fetches at all</b> — the platform
 * asked a {@code HistoryRow} for its child count <b>zero</b> times, so an expanded version row showed
 * {@link HistoryBrowserView#READING_CHANGES} and stayed that way. The ledger entry for 2026-11-02 has the
 * figures and the test that was green on a different row's children.
 *
 * <p>So the read is triggered by the <b>tree's own {@code SWT.Expand}</b> as well, registered in
 * {@link #inputChanged} — the gesture itself, and the one mechanism here that is known to fire rather than
 * assumed to. Both triggers remain and {@code fetching} keeps them to one round trip per version. The
 * placeholder is deliberately <em>not</em> a trigger: {@link #listenForExpansions} says why, and two tests say
 * it louder.
 *
 * <p>The collapsed expander is drawn from the version summary's own operation count ({@code entry().operations()}) —
 * a cheap estimate that needs no fetch. That raw count can differ from the fetched, {@code Canonization}-reduced list
 * (an inert edit drops out), so on expansion the authoritative count is recomputed from the fetched list and the
 * child count is corrected; the only visible effect of a mismatch is an expander that resolves to fewer (or zero)
 * rows once opened.
 */
public final class HistoryTreeContentProvider implements ILazyTreeContentProvider {

    /**
     * Supplies a version's own change set — the operations to show under its row. Implemented over the kit model.
     *
     * <p>This interface, the class and its constructor are <b>public for one reason</b>, and it is worth stating
     * because nothing else in the workbench needs them: the per-version supersession below cannot be asserted
     * through the view. Two attempts tried and are recorded in the design ledger for 2026-11-01 — driving
     * {@code updateChildCount} by expanding rows through SWTBot produced one change-set read and no job, and the
     * on-screen placeholder turned out not to mean a read was in flight. What a test can do deterministically is
     * what the <em>platform</em> does: call {@link #updateChildCount} itself, against a source it controls. That
     * needs this seam visible, so it is, with this note instead of a {@code @VisibleForTesting} nobody can check.
     */
    public interface OperationSource {
        List<AbstractOperation> operationsOf(VersionId version);
    }

    /** Stands in for a version's change package while it is being read; rendered by {@code String.valueOf}. */
    record Fetching(VersionId version) {

        @Override
        public String toString() {
            return HistoryBrowserView.READING_CHANGES;
        }
    }

    private final OperationSource source;
    private final Map<VersionId, List<AbstractOperation>> cache = new HashMap<>();
    private final Set<VersionId> fetching = new HashSet<>();
    private TreeViewer viewer;

    /** The {@code SWT.Expand} hook, registered once per viewer; it dies with the tree. */
    private Listener expansions;

    public HistoryTreeContentProvider(OperationSource source) {
        this.source = source;
    }

    @Override
    public void inputChanged(Viewer newViewer, Object oldInput, Object newInput) {
        this.viewer = (TreeViewer) newViewer;
        cache.clear(); // a fresh project or element scope: drop any previously fetched change sets
        fetching.clear();
        listenForExpansions();
    }

    /**
     * Registers the trigger that actually reads a version's change package: the tree's own {@code SWT.Expand}.
     *
     * <h2>Why not {@link #updateChildCount}, which is the contract for this</h2>
     * Because the platform never calls it for a version row. Counters in both methods over the whole workbench
     * UI suite recorded <b>19 placeholders handed to version rows and no fetches at all</b> — zero
     * {@code updateChildCount} calls with a {@code HistoryRow} — so the read this class promises "only when the
     * row is expanded" never happened, and an expanded row sat on {@link HistoryBrowserView#READING_CHANGES}
     * for good. The trigger stays in {@code updateChildCount} as well, because it is the right place and it
     * works when it fires; it simply cannot be the only one.
     *
     * <h2>Why not the placeholder, which was the first thing tried</h2>
     * {@link #updateElement} hands out a {@link Fetching} placeholder for <b>collapsed</b> rows too — the tree
     * materializes a row's first child to decide whether to draw an expander. Fetching there made every visible
     * row read its change package as soon as the browser opened, which is the one cost this class exists to
     * avoid ("opening the browser costs no per-version change-set calls", above). Two tests caught it inside a
     * minute by reporting rows that had skipped their estimate and gone straight to their settled counts.
     *
     * <p>So the trigger is the gesture itself. A previous run established that this event <em>is</em> delivered
     * to listeners on the tree — a listener of its own counted two of them — which is what makes this the one
     * mechanism here that is known to fire rather than assumed to.
     */
    private void listenForExpansions() {
        if (expansions != null || viewer == null || viewer.getTree().isDisposed()) {
            return;
        }
        expansions = event -> {
            if (event.item instanceof TreeItem item && item.getData() instanceof HistoryRow row
                    && !cache.containsKey(row.entry().id())) {
                fetch(row); // `fetching` makes a second expansion of the same row free
            }
        };
        viewer.getTree().addListener(SWT.Expand, expansions);
    }

    /**
     * The platform's contract, and the one a test drives directly: it must answer <em>now</em>, so an unfetched
     * version answers with one placeholder child and a read in flight.
     */
    @Override
    public void updateChildCount(Object element, int currentChildCount) {
        // Called for the input and for a node being expanded, and it has to answer synchronously. For a version
        // whose change set has not been read yet, the answer is one placeholder child and a fetch in flight.
        if (element instanceof HistoryRow row && !cache.containsKey(row.entry().id())) {
            if (currentChildCount != 1) {
                viewer.setChildCount(element, 1);
            }
            fetch(row);
            return;
        }
        int count = authoritativeChildCount(element);
        if (count != currentChildCount) {
            viewer.setChildCount(element, count);
        }
    }

    /**
     * Reads {@code row}'s change package off the display thread, then corrects its child count.
     *
     * <p>Guarded by {@code fetching} rather than relying on supersession: {@code updateChildCount} is called
     * again for the same row while the read is in flight — collapsing and re-expanding does it — and two reads
     * of the same version are waste, not a race.
     */
    private void fetch(HistoryRow row) {
        VersionId id = row.entry().id();
        if (!fetching.add(id)) {
            return;
        }
        ViewRefresh.into(viewer.getTree(), id, "Reading the change package for " + id.value() + "…",
                () -> List.copyOf(source.operationsOf(id)),
                operations -> settle(row, id, operations),
                // No server history, or a transient failure: the version shows with no changes, which is what
                // this did before the fetch moved — the behaviour is preserved, only the thread changed.
                failed -> settle(row, id, List.of()));
    }

    private void settle(HistoryRow row, VersionId id, List<AbstractOperation> operations) {
        fetching.remove(id);
        cache.put(id, operations);
        if (viewer != null && !viewer.getTree().isDisposed()) {
            viewer.setChildCount(row, operations.size());
            viewer.refresh(row);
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

    /** Never fetches now: an unfetched version is handled above, so a cached list is all this needs. */
    private int authoritativeChildCount(Object node) {
        if (node instanceof HistoryRow row) {
            return cache.getOrDefault(row.entry().id(), List.of()).size();
        }
        if (node instanceof Fetching) {
            return 0;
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
        if (node instanceof Fetching) {
            return 0;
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
            List<AbstractOperation> ops = cache.get(row.entry().id());
            if (ops == null) {
                return index == 0 ? new Fetching(row.entry().id()) : null; // the read is in flight
            }
            return index >= 0 && index < ops.size() ? ops.get(index) : null;
        }
        if (parent instanceof LocalRevisionRow local) {
            List<AbstractOperation> ops = local.pending();
            return index >= 0 && index < ops.size() ? ops.get(index) : null;
        }
        return ChangeNodes.childAt(parent, index);
    }
}
