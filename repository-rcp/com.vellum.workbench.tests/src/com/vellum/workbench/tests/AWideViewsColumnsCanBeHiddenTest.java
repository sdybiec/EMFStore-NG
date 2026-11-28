package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;

import com.vellum.workbench.ui.HideableColumns;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.junit.Test;

/**
 * The wide read-only views let the user hide and show columns from a menu on the header, and remember the choice
 * ({@link HideableColumns}). Results are collected on the UI thread and asserted after it, because an assertion that
 * fails inside a {@code syncExec} does not fail the test ({@code GeneratedEditorOpenTest}).
 */
public class AWideViewsColumnsCanBeHiddenTest extends WorkbenchBotTest {

    @Test
    public void aColumnHidesShowsAtItsWidthAndStaysHiddenNextTime() {
        String key = "test.hideable." + System.nanoTime();
        Map<String, Object> seen = new LinkedHashMap<>();

        onUiThread((VoidResult) () -> {
            Shell shell = new Shell(PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell());
            try {
                Table table = table(shell);
                HideableColumns columns = HideableColumns.install(table, key);
                seen.put("hide B", columns.setVisible("B", false));
                seen.put("B width", table.getColumn(1).getWidth());
                seen.put("B resizable", table.getColumn(1).getResizable());
                seen.put("hidden", columns.hidden());
                seen.put("next time", HideableColumns.install(table(shell), key).hidden());
                seen.put("show B", columns.setVisible("B", true));
                seen.put("B width again", table.getColumn(1).getWidth());
                seen.put("hide A", columns.setVisible("A", false));
                columns.setVisible("B", false);
                seen.put("hide the last", columns.setVisible("C", false));
                seen.put("C shown", table.getColumn(2).getWidth() > 0); // GTK widens the last column to fill
                seen.put("no such column", columns.setVisible("Z", false));
                columns.setVisible("A", true);
                columns.setVisible("B", true);
                seen.put("after showing all", HideableColumns.install(table(shell), key).hidden());
            } finally {
                shell.dispose();
            }
        });

        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("hide B", true);
        expected.put("B width", 0);
        expected.put("B resizable", false);
        expected.put("hidden", List.of("B"));
        expected.put("next time", List.of("B"));
        expected.put("show B", true);
        expected.put("B width again", 90);
        expected.put("hide A", true);
        expected.put("hide the last", false);
        expected.put("C shown", true);
        expected.put("no such column", false);
        expected.put("after showing all", List.of());
        assertEquals(expected, seen);
    }

    /** A click on the header gets the columns' menu, and a click on a row still gets the view's own. */
    @Test
    public void theHeaderGetsTheColumnMenuAndARowKeepsItsOwn() {
        String key = "test.hideable.menu." + System.nanoTime();
        Map<String, Object> seen = new LinkedHashMap<>();

        onUiThread((VoidResult) () -> {
            Shell shell = new Shell(PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell());
            try {
                Table table = table(shell);
                Menu rows = new Menu(table);
                table.setMenu(rows);
                HideableColumns columns = HideableColumns.install(table, key);
                columns.setVisible("C", false);

                rightClick(table, true);
                seen.put("header", table.getMenu() == columns.headerMenu());
                columns.headerMenu().notifyListeners(SWT.Show, new Event());
                seen.put("items", items(columns.headerMenu()));
                rightClick(table, false);
                seen.put("row", table.getMenu() == rows);
                rightClick(table, true);
                seen.put("header again", table.getMenu() == columns.headerMenu());
            } finally {
                shell.dispose();
            }
        });

        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("header", true);
        expected.put("items", List.of("A [x]", "B [x]", "C [ ]", "-", "Show All Columns"));
        expected.put("row", true);
        expected.put("header again", true);
        assertEquals(expected, seen);
    }

    /**
     * Each of the four views has it on its table. Found by column title, visible or not: Join Diagnostics hides its
     * table while there is nothing to show.
     */
    @Test
    public void theFourWideViewsOfferIt() {
        Map<String, Object> seen = new LinkedHashMap<>();
        Map<String, String> views = new LinkedHashMap<>();
        views.put("com.vellum.workbench.dev.syncTrace", "Detail");
        views.put("com.vellum.workbench.dev.clientHealth", "Summary");
        views.put("com.vellum.workbench.ui.joinDiagnostics", "Cause");
        views.put("com.vellum.workbench.ui.historyBrowser", "Tags");

        onUiThread((VoidResult) () -> {
            IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
            for (Map.Entry<String, String> view : views.entrySet()) {
                try {
                    page.showView(view.getKey());
                    Composite control = columnsHolding(page.getWorkbenchWindow().getShell(), view.getValue());
                    if (control == null) {
                        seen.put(view.getKey(), "no table with a " + view.getValue() + " column");
                        continue;
                    }
                    HideableColumns columns = HideableColumns.of(control);
                    if (columns == null) {
                        seen.put(view.getKey(), "its table has no column menu");
                        continue;
                    }
                    columns.headerMenu().notifyListeners(SWT.Show, new Event());
                    seen.put(view.getKey(), items(columns.headerMenu()).contains(view.getValue() + " [x]"));
                } catch (Exception failed) {
                    seen.put(view.getKey(), String.valueOf(failed));
                }
            }
        });

        Map<String, Object> expected = new LinkedHashMap<>();
        views.keySet().forEach(id -> expected.put(id, true));
        assertEquals(expected, seen);
    }

    private static Table table(Shell shell) {
        shell.setSize(420, 300);
        Table table = new Table(shell, SWT.BORDER | SWT.FULL_SELECTION);
        table.setHeaderVisible(true);
        table.setBounds(0, 0, 400, 280);
        column(table, "A", 80);
        column(table, "B", 90);
        column(table, "C", 70);
        shell.open();
        return table;
    }

    private static void column(Table table, String title, int width) {
        TableColumn column = new TableColumn(table, SWT.NONE);
        column.setText(title);
        column.setWidth(width);
    }

    /** A right click, as the platform reports it, on the header or on the body below it. */
    private static void rightClick(Composite control, boolean onHeader) {
        Rectangle area = control.getClientArea();
        int headerHeight =
                control instanceof Table table ? table.getHeaderHeight() : ((Tree) control).getHeaderHeight();
        int y = onHeader ? area.y + Math.max(1, headerHeight / 2) : area.y + headerHeight + 5;
        Point at = control.toDisplay(5, y);
        Event event = new Event();
        event.x = at.x;
        event.y = at.y;
        control.notifyListeners(SWT.MenuDetect, event);
    }

    private static List<String> items(Menu menu) {
        List<String> items = new ArrayList<>();
        for (MenuItem item : menu.getItems()) {
            items.add((item.getStyle() & SWT.SEPARATOR) != 0 ? "-"
                    : (item.getStyle() & SWT.CHECK) != 0 ? item.getText() + (item.getSelection() ? " [x]" : " [ ]")
                    : item.getText());
        }
        return items;
    }

    /** The table or tree under {@code root} with a column titled {@code title}. */
    private static Composite columnsHolding(Composite root, String title) {
        for (Control child : root.getChildren()) {
            if (child instanceof Table table) {
                for (TableColumn column : table.getColumns()) {
                    if (title.equals(column.getText())) {
                        return table;
                    }
                }
            }
            if (child instanceof Tree tree) {
                for (org.eclipse.swt.widgets.TreeColumn column : tree.getColumns()) {
                    if (title.equals(column.getText())) {
                        return tree;
                    }
                }
            }
            if (child instanceof Composite composite) {
                Composite found = columnsHolding(composite, title);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
