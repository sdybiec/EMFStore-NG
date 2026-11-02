package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.history.HistoryEntry;
import com.humanfactor.emf.repository.clientkit.history.HistoryMarker;
import com.humanfactor.emf.repository.clientkit.history.HistoryRow;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.HistoryTreeContentProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * The lazy History Browser tree reads each version's change package on its <b>own</b> stream, so expanding a
 * second row does not discard the first row's result.
 *
 * <h2>Why this is here and not at the seam or in the view</h2>
 * {@code ViewRefreshDropsASupersededReadTest.aReadOnAnotherStreamIsNotSuperseded} proves that
 * {@code ViewRefresh} keeps two named streams apart. It cannot prove that <b>this provider passes the version as
 * the stream</b> — that is wiring, and wiring is what breaks. Two attempts to prove it through the real view
 * failed, and the design ledger for 2026-11-01 records both: expanding rows through SWTBot produced exactly one
 * change-set read at the gateway and no change-package job, and the on-screen placeholder turned out not to mean
 * a read was in flight.
 *
 * <p>So this drives the provider the way the <b>platform</b> does — {@link
 * HistoryTreeContentProvider#updateChildCount} is the method JFace calls when a row is expanded, and calling it
 * directly is the only way to say <em>which</em> row is being expanded and when. The class, its
 * {@code OperationSource} and its constructor are public for exactly this, with the reason written at the seam.
 *
 * <h2>Why the child counts are the observable, and why they are four different numbers</h2>
 * The earlier attempts failed on an ambiguous signal, so every state here has its own number and no state has to
 * be inferred:
 *
 * <ul>
 *   <li><b>7</b> — the version summary's own operation count, which {@code updateElement} sets as a cheap
 *       estimate when the row is materialized. No read has happened.</li>
 *   <li><b>1</b> — the placeholder: a read is in flight. This is the state the earlier attempts could not tell
 *       apart from the estimate, because there it happened to be 1 as well.</li>
 *   <li><b>3</b> and <b>2</b> — what the two rows' reads actually return. Different from each other, so a row
 *       cannot pass by being rendered with its neighbour's answer.</li>
 * </ul>
 *
 * <p>The failure this is aimed at is one line: supersession keyed on the <em>control</em> rather than the
 * version. Then expanding the second row bumps the only generation there is, the first row's result is dropped
 * on arrival, and that row keeps its placeholder for good — every row after the first, in a browser whose whole
 * point is reading change packages row by row.
 *
 * <p>Requires a display ({@code xvfb-run}).
 */
public final class LazyHistoryRowsAreSupersededPerVersionTest extends WorkbenchBotTest {

    private static final long PATIENCE_SECONDS = 30;

    /** The summary's operation count: the estimate a materialized row shows before anything is read. */
    private static final int ESTIMATE = 7;

    private static final VersionId FIRST = new VersionId("v-first");
    private static final VersionId SECOND = new VersionId("v-second");

    /** What each version's read returns — distinct sizes, so no row can pass on another's answer. */
    private static final Map<VersionId, Integer> OPERATION_COUNTS = Map.of(FIRST, 3, SECOND, 2);

    private final Map<VersionId, CountDownLatch> held = new ConcurrentHashMap<>();
    private final Map<VersionId, CountDownLatch> entered = new ConcurrentHashMap<>();

    private Shell shell;
    private Tree tree;
    private TreeViewer viewer;
    private HistoryTreeContentProvider provider;
    private HistoryRow firstRow;
    private HistoryRow secondRow;

    @Before
    public void openATree() {
        firstRow = row(FIRST);
        secondRow = row(SECOND);
        held.put(FIRST, new CountDownLatch(1));
        entered.put(FIRST, new CountDownLatch(1));

        onUiThread((VoidResult) () -> {
            shell = new Shell(Display.getCurrent());
            shell.setSize(600, 300);
            shell.setLayout(new FillLayout());
            viewer = new TreeViewer(shell, SWT.VIRTUAL | SWT.BORDER);
            tree = viewer.getTree();
            provider = new HistoryTreeContentProvider(this::operationsOf);
            viewer.setContentProvider(provider);
            viewer.setLabelProvider(new LabelProvider());
            viewer.setInput(List.of(firstRow, secondRow));
            shell.open(); // visible, so the virtual rows materialize the way they do in the real view
        });
        // Two rows, and both MATERIALIZED: the estimate is set by updateElement when a row is painted, so a
        // tree with the right item count is not yet a tree whose rows have been through the provider.
        bot.waitUntil(until(() -> itemCount() == 2 && childrenOf(0) == ESTIMATE && childrenOf(1) == ESTIMATE,
                () -> "the two version rows never materialized on their estimates: " + itemCount() + " rows, "
                        + "children " + childrenOf(0) + " and " + childrenOf(1)),
                PATIENCE_SECONDS * 1000);
    }

    @After
    public void closeTheTree() {
        held.values().forEach(CountDownLatch::countDown); // never leave a worker parked, whatever failed
        onUiThread((VoidResult) () -> {
            if (shell != null && !shell.isDisposed()) {
                shell.dispose();
            }
        });
        // Hand focus back to the workbench window. A test shell that opens and closes leaves SWTBot with NO
        // active shell, and the next class to call bot.activeShell() dies on "The widget was null" -- which is
        // what DisconnectedActionsTest did when this test was first run. HistoryTreePrototypeTest's teardown
        // already carries this line; it is needed by every test here that opens a shell of its own.
        onUiThread((VoidResult) () -> {
            org.eclipse.ui.IWorkbenchWindow window =
                    org.eclipse.ui.PlatformUI.getWorkbench().getActiveWorkbenchWindow();
            if (window != null) {
                window.getShell().forceActive();
            }
        });
    }

    @Test
    public void expandingASecondRowDoesNotDiscardTheFirstRowsChangePackage() {
        assertEquals("a materialized row should start on the summary's estimate, with nothing read yet",
                ESTIMATE, childrenOf(0));

        // Expand the first row. Its read is held inside the source, so it stays in flight.
        int firstBefore = childrenOf(0);
        onUiThread((VoidResult) () -> provider.updateChildCount(firstRow, firstBefore));
        awaitEntered(FIRST);
        assertEquals("the held row should be showing its one placeholder child", 1, childrenOf(0));

        // Expand the second row while the first is still reading. This is the step that bumps a shared
        // generation, and the one the whole stream parameter exists for.
        int secondBefore = childrenOf(1);
        onUiThread((VoidResult) () -> provider.updateChildCount(secondRow, secondBefore));
        bot.waitUntil(until(() -> childrenOf(1) == OPERATION_COUNTS.get(SECOND),
                () -> "the second row never settled: " + childrenOf(1) + " children"),
                PATIENCE_SECONDS * 1000);

        held.get(FIRST).countDown();
        waitUntilNoChangePackageJobRemains();
        drainTheDisplay();

        assertEquals("the first row's change package was dropped as superseded after the second row was "
                        + "expanded — it is still showing its placeholder, which is what every row after the "
                        + "first would do if these reads shared one stream instead of one per version",
                (int) OPERATION_COUNTS.get(FIRST), childrenOf(0));
        assertEquals("the second row lost its own result to the first", (int) OPERATION_COUNTS.get(SECOND),
                childrenOf(1));
    }

    // ---------------------------------------------------------------------------------------------------------

    /**
     * The {@code OperationSource} the provider reads through — the seam this test exists to drive.
     *
     * <p>Runs on a worker, under {@code ViewRefresh}. A version with a latch waits for the test to release it;
     * everything else answers at once.
     */
    private List<AbstractOperation> operationsOf(VersionId version) {
        CountDownLatch hold = held.get(version);
        if (hold != null) {
            entered.get(version).countDown();
            try {
                assertTrue("the test never released " + version.value(),
                        hold.await(PATIENCE_SECONDS, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
        }
        List<AbstractOperation> operations = new ArrayList<>();
        for (int i = 0; i < OPERATION_COUNTS.getOrDefault(version, 0); i++) {
            operations.add(new AttributeOperation(ModelElementId.create(), "name", "before " + i, "after " + i));
        }
        return operations;
    }

    private void awaitEntered(VersionId version) {
        try {
            assertTrue("the read for " + version.value() + " never reached the source, so nothing is in flight "
                    + "and this test would assert nothing",
                    entered.get(version).await(PATIENCE_SECONDS, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted waiting for a read to start", interrupted);
        }
    }

    /** The child count of root row {@code index}, which is how every state of a row is told apart here. */
    private int childrenOf(int index) {
        return onUiThread((Result<Integer>) () -> tree.getItem(index).getItemCount());
    }

    private int itemCount() {
        return onUiThread((Result<Integer>) () -> tree.getItemCount());
    }

    /**
     * Waits until no change-package read is left anywhere in the platform.
     *
     * <p>{@code find(null)} is every job the manager knows — waiting, running or sleeping — so this is a fact
     * rather than a guess about timing, and the name is the one {@code fetch} gives its job.
     */
    private void waitUntilNoChangePackageJobRemains() {
        bot.waitUntil(until(() -> {
            for (Job job : Job.getJobManager().find(null)) {
                if (job.getName() != null && job.getName().startsWith("Reading the change package for ")) {
                    return false;
                }
            }
            return true;
        }, () -> "a change-package read is still running"), PATIENCE_SECONDS * 1000);
    }

    /** Everything {@code asyncExec}'d before this call has run, or been dropped, by the time it returns. */
    private static void drainTheDisplay() {
        onUiThread((VoidResult) () -> {
            // Nothing: SWT runs queued asyncExec runnables in order, so arriving here is the proof.
        });
    }

    private static HistoryRow row(VersionId version) {
        return new HistoryRow(new HistoryEntry(version, "main", "alice", "commit " + version.value(),
                ESTIMATE, false, null, null, List.of()), Set.<HistoryMarker>of(), 0);
    }

    private static DefaultCondition until(java.util.function.BooleanSupplier test,
                                          java.util.function.Supplier<String> failure) {
        return new DefaultCondition() {
            @Override
            public boolean test() {
                return test.getAsBoolean();
            }

            @Override
            public String getFailureMessage() {
                return failure.get();
            }
        };
    }
}
