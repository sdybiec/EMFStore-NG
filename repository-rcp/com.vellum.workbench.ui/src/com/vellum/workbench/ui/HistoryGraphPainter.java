package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.history.HistoryGraphLayout.EdgeKind;
import com.humanfactor.emf.repository.clientkit.history.HistoryGraphLayout.GraphNode;
import com.humanfactor.emf.repository.clientkit.history.HistoryGraphLayout.Pos;
import com.humanfactor.emf.repository.clientkit.history.HistoryGraphLayout.Segment;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Display;

/**
 * Draws one row of the version graph into the History Browser's Branches column (Phase 2 of drill-down
 * {@code vellum-rcp-history-browser-tree.md}) — the thin SWT side of the pure {@code HistoryGraphLayout}. Given a row's
 * {@link GraphNode} and the cell bounds from a {@code SWT.PaintItem} event, it paints the line segments and the
 * commit dot; the geometry (lanes, parent/merge edges) is all the layout's, so this only maps lane/position to
 * pixels and picks a per-lane colour. Lane colours are the display's managed system colours, so nothing needs
 * disposing and the graph follows the platform theme.
 */
public final class HistoryGraphPainter {

    static final int LANE_WIDTH = 16; // horizontal distance between lanes, px
    private static final int MARGIN = 8;
    private static final int DOT_RADIUS = 4;

    private final Color[] laneColors;

    public HistoryGraphPainter(Display display) {
        // A small rotating palette of managed system colours — theme-aware, never disposed.
        this.laneColors = new Color[] {
                display.getSystemColor(SWT.COLOR_BLUE),
                display.getSystemColor(SWT.COLOR_DARK_GREEN),
                display.getSystemColor(SWT.COLOR_DARK_MAGENTA),
                display.getSystemColor(SWT.COLOR_DARK_CYAN),
                display.getSystemColor(SWT.COLOR_DARK_YELLOW),
                display.getSystemColor(SWT.COLOR_DARK_RED),
        };
    }

    /** Paints {@code node}'s segments and dot within {@code cell}; {@code branchName} is drawn beside the graph. */
    public void paint(GC gc, Rectangle cell, GraphNode node, int laneCount, String branchName) {
        int previousLineWidth = gc.getLineWidth();
        gc.setLineWidth(2);
        gc.setAntialias(SWT.ON);

        for (Segment segment : node.segments()) {
            gc.setForeground(laneColor(segment.colorLane()));
            // A merge line (the cross-branch second parent) is dashed, distinguishing it from the primary history line.
            gc.setLineStyle(segment.kind() == EdgeKind.MERGE ? SWT.LINE_DASH : SWT.LINE_SOLID);
            gc.drawLine(laneX(cell, segment.fromLane()), posY(cell, segment.fromPos()),
                    laneX(cell, segment.toLane()), posY(cell, segment.toPos()));
        }
        gc.setLineStyle(SWT.LINE_SOLID);

        // The commit dot in its lane, filled with the lane colour; HEAD/BASE get a highlight ring.
        int cx = laneX(cell, node.lane());
        int cy = posY(cell, Pos.MID);
        gc.setBackground(laneColor(node.lane()));
        gc.fillOval(cx - DOT_RADIUS, cy - DOT_RADIUS, DOT_RADIUS * 2, DOT_RADIUS * 2);
        if (node.head() || node.base()) {
            gc.setForeground(gc.getDevice().getSystemColor(SWT.COLOR_LIST_FOREGROUND));
            gc.drawOval(cx - DOT_RADIUS - 1, cy - DOT_RADIUS - 1, (DOT_RADIUS + 1) * 2, (DOT_RADIUS + 1) * 2);
        }

        // The branch name to the right of the lanes, so the lane still reads as a labelled ref (as in the mockup).
        if (branchName != null && !branchName.isBlank()) {
            gc.setLineWidth(previousLineWidth);
            gc.setForeground(gc.getDevice().getSystemColor(SWT.COLOR_LIST_FOREGROUND));
            int textX = cell.x + MARGIN + laneCount * LANE_WIDTH + 6;
            int textY = cell.y + (cell.height - gc.getFontMetrics().getHeight()) / 2;
            gc.drawText(branchName, textX, textY, true);
        }
        gc.setLineWidth(previousLineWidth);
    }

    /**
     * Paints the pass-through lanes of an expanded version onto one of its change (child) rows, so the version graph
     * reads as one continuous whole through the change package instead of breaking at each expanded row. The lanes are
     * those leaving the bottom of the version's cell — the ones that carry on to the next version below — and they are
     * drawn in the <em>same lane colours and style</em> as the collapsed graph (a merge lane stays dashed), so
     * expanding a version does not change how its lanes look.
     */
    public void paintPassThrough(GC gc, Rectangle cell, GraphNode versionNode) {
        int previousLineWidth = gc.getLineWidth();
        gc.setLineWidth(2);
        for (Segment segment : versionNode.segments()) {
            int lane = laneExitingBottom(segment);
            if (lane >= 0) {
                gc.setForeground(laneColor(segment.colorLane()));
                gc.setLineStyle(segment.kind() == EdgeKind.MERGE ? SWT.LINE_DASH : SWT.LINE_SOLID);
                int x = laneX(cell, lane);
                gc.drawLine(x, cell.y, x, cell.y + cell.height);
            }
        }
        gc.setLineStyle(SWT.LINE_SOLID);
        gc.setLineWidth(previousLineWidth);
    }

    /** The local (uncommitted) row's node: a hollow dot in lane 0 with a dashed connector down to the committed line. */
    public void paintLocal(GC gc, Rectangle cell) {
        int previousLineWidth = gc.getLineWidth();
        int cx = laneX(cell, 0);
        int cy = posY(cell, Pos.MID);
        Color shadow = gc.getDevice().getSystemColor(SWT.COLOR_WIDGET_NORMAL_SHADOW);

        gc.setForeground(shadow);
        gc.setLineWidth(2);
        gc.setLineStyle(SWT.LINE_DASH);
        gc.drawLine(cx, cy, cx, cell.y + cell.height); // dashed: not yet part of the committed history
        gc.setLineStyle(SWT.LINE_SOLID);
        gc.drawOval(cx - DOT_RADIUS, cy - DOT_RADIUS, DOT_RADIUS * 2, DOT_RADIUS * 2); // hollow dot

        gc.setForeground(gc.getDevice().getSystemColor(SWT.COLOR_LIST_FOREGROUND));
        int textX = cell.x + MARGIN + LANE_WIDTH + 6;
        int textY = cell.y + (cell.height - gc.getFontMetrics().getHeight()) / 2;
        gc.drawText("local", textX, textY, true);
        gc.setLineWidth(previousLineWidth);
    }

    /** The lane a segment carries to the bottom edge of its cell (so it continues below), or {@code -1}. */
    private static int laneExitingBottom(Segment segment) {
        if (segment.toPos() == Pos.BOTTOM) {
            return segment.toLane();
        }
        if (segment.fromPos() == Pos.BOTTOM) {
            return segment.fromLane();
        }
        return -1;
    }

    /** The pixel width the graph needs for {@code laneCount} lanes (before the branch label). */
    public static int lanesWidth(int laneCount) {
        return MARGIN + Math.max(laneCount, 1) * LANE_WIDTH;
    }

    private Color laneColor(int lane) {
        return laneColors[Math.floorMod(lane, laneColors.length)];
    }

    private static int laneX(Rectangle cell, int lane) {
        return cell.x + MARGIN + lane * LANE_WIDTH + LANE_WIDTH / 2;
    }

    private static int posY(Rectangle cell, Pos pos) {
        return switch (pos) {
            case TOP -> cell.y;
            case MID -> cell.y + cell.height / 2;
            case BOTTOM -> cell.y + cell.height;
        };
    }
}
