package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;

import com.humanfactor.emf.repository.clientkit.history.HistoryEntry;
import com.humanfactor.emf.repository.clientkit.history.HistoryGraphLayout;
import com.humanfactor.emf.repository.clientkit.history.HistoryGraphLayout.GraphNode;
import com.humanfactor.emf.repository.clientkit.history.HistoryMarker;
import com.humanfactor.emf.repository.clientkit.history.HistoryRow;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.HistoryGraphPainter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.ImageLoader;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.junit.Test;

/**
 * Renders a <b>branch-and-merge</b> version graph through the production {@link HistoryGraphLayout} (kit) and
 * {@link HistoryGraphPainter} (RCP) and captures it collapsed and expanded — the multi-lane case the live History
 * Browser can't show today (its view binds to a single branch's linear history). This drives the exact geometry the
 * layout computes and the exact painter the view uses; it just scripts the rows (trunk + an {@code April} branch that
 * merges back) and paints them into an off-screen image, so the branch lane, the merge (dashed) edge, and the
 * pass-through lanes on expanded change rows are all real output. Requires a display ({@code xvfb-run}).
 */
public class HistoryGraphRenderTest extends WorkbenchBotTest {

    private static final int ROW_H = 26;
    private static final int HEADER_H = 28;
    private static final int W = 560;
    private static final int CHANGES_X = 12;
    private static final int GRAPH_X = 150;
    private static final int GRAPH_W = 150;
    private static final int MSG_X = 308;

    /** A rendered row: a version (with its graph node) or an indented change row (drawing pass-through lanes). */
    private record VisualRow(String col0, String message, GraphNode node, GraphNode passThrough, String branch) {
        static VisualRow version(String label, String message, GraphNode node, String branch) {
            return new VisualRow(label, message, node, null, branch);
        }

        static VisualRow change(String label, GraphNode enclosing) {
            return new VisualRow("      " + label, "", null, enclosing, null);
        }
    }

    @Test
    public void rendersABranchAndMergeGraphCollapsedAndExpanded() {
        // Newest first: v7 (trunk) merges the April branch (v6); April forked from v5.
        List<HistoryRow> rows = List.of(
                row("v7", 0, "v5", "v6", HistoryMarker.HEAD),   // merge commit: previous v5 (trunk), mergedFrom v6
                row("v6", 1, "v5", null),                       // the April branch commit
                row("v5", 0, "v4", null),
                row("v4", 0, "v3", null),
                row("v3", 0, "v2", null),
                row("v2", 0, "v1", null),
                row("v1", 0, "v0", null),
                row("v0", 0, null, null, HistoryMarker.BASE));  // root
        HistoryGraphLayout layout = HistoryGraphLayout.of(rows);
        assertEquals("the branch takes a second lane", 2, layout.laneCount());

        List<VisualRow> collapsed = List.of(
                version("v7", "Added Invoice (merge April)", node(layout, "v7"), "trunk"),
                version("v6", "Fixed Orders for April", node(layout, "v6"), "April"),
                version("v5", "Fixed Orders for March", node(layout, "v5"), "trunk"),
                version("v4", "Fixed Orders for Feb", node(layout, "v4"), "trunk"),
                version("v3", "Fixed Orders for Jan", node(layout, "v3"), "trunk"),
                version("v2", "Add customers", node(layout, "v2"), "trunk"),
                version("v1", "Add books", node(layout, "v1"), "trunk"),
                version("v0", "Initial commit", node(layout, "v0"), "trunk"));

        // Expanded: disclose the April commit and the March commit into a change row, drawing their pass-through lanes.
        List<VisualRow> expanded = new ArrayList<>();
        for (VisualRow row : collapsed) {
            expanded.add(row);
            if ("v6".equals(row.col0())) {
                expanded.add(VisualRow.change("Set firstName in Writer Ada", node(layout, "v6")));
            } else if ("v5".equals(row.col0())) {
                expanded.add(VisualRow.change("Set title in Book Orders", node(layout, "v5")));
            }
        }

        UIThreadRunnable.syncExec((VoidResult) () -> {
            Display display = Display.getCurrent();
            render(display, layout, collapsed, "target/screenshots/branch-collapsed.png");
            render(display, layout, expanded, "target/screenshots/branch-expanded.png");
        });
    }

    // ---- rendering -----------------------------------------------------------------------------------------------

    private void render(Display display, HistoryGraphLayout layout, List<VisualRow> rows, String path) {
        int height = HEADER_H + rows.size() * ROW_H + 8;
        Image image = new Image(display, W, height);
        GC gc = new GC(image);
        try {
            HistoryGraphPainter painter = new HistoryGraphPainter(display);
            gc.setAntialias(SWT.ON);
            gc.setBackground(display.getSystemColor(SWT.COLOR_LIST_BACKGROUND));
            gc.fillRectangle(0, 0, W, height);

            // Header row.
            gc.setForeground(display.getSystemColor(SWT.COLOR_WIDGET_DARK_SHADOW));
            int headerY = (HEADER_H - gc.getFontMetrics().getHeight()) / 2;
            gc.drawText("Changes", CHANGES_X, headerY, true);
            gc.drawText("Branches", GRAPH_X + 8, headerY, true);
            gc.drawText("Commit Message", MSG_X, headerY, true);
            gc.drawLine(0, HEADER_H - 1, W, HEADER_H - 1);

            int y = HEADER_H;
            for (VisualRow row : rows) {
                Rectangle graphCell = new Rectangle(GRAPH_X, y, GRAPH_W, ROW_H);
                int textY = y + (ROW_H - gc.getFontMetrics().getHeight()) / 2;

                gc.setForeground(display.getSystemColor(SWT.COLOR_LIST_FOREGROUND));
                gc.drawText(row.col0(), CHANGES_X, textY, true);
                if (row.node() != null) {
                    painter.paint(gc, graphCell, row.node(), layout.laneCount(), row.branch());
                } else if (row.passThrough() != null) {
                    painter.paintPassThrough(gc, graphCell, row.passThrough());
                }
                if (row.message() != null && !row.message().isEmpty()) {
                    gc.setForeground(display.getSystemColor(SWT.COLOR_LIST_FOREGROUND));
                    gc.drawText(row.message(), MSG_X, textY, true);
                }
                y += ROW_H;
            }
            save(image, path);
        } finally {
            gc.dispose();
            image.dispose();
        }
    }

    private static void save(Image image, String path) {
        ImageLoader loader = new ImageLoader();
        loader.data = new ImageData[] {image.getImageData()};
        loader.save(path, SWT.IMAGE_PNG);
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private static GraphNode node(HistoryGraphLayout layout, String id) {
        return layout.nodeFor(VersionId.of(id));
    }

    private static HistoryRow row(String id, int lane, String previous, String mergedFrom, HistoryMarker... markers) {
        HistoryEntry entry = new HistoryEntry(VersionId.of(id), lane == 1 ? "April" : "trunk", "alice", "msg " + id,
                1, false, previous == null ? null : VersionId.of(previous),
                mergedFrom == null ? null : VersionId.of(mergedFrom), List.of());
        return new HistoryRow(entry, Set.of(markers), lane);
    }

    private static VisualRow version(String label, String message, GraphNode node, String branch) {
        return VisualRow.version(label, message, node, branch);
    }
}
