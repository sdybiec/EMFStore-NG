package com.vellum.workbench.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Item;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeColumn;
import org.osgi.service.prefs.BackingStoreException;

/**
 * Lets the user hide and show a wide table's or tree's columns from a menu on its header, and remembers which are
 * hidden for that view across sessions.
 *
 * <h2>Why, and why this way</h2>
 * Four read-only views carry more columns than most uses need: Sync Trace and Client Health (ten each), Join
 * Diagnostics and the History Browser. Hiding the less-used ones saves the space. The alternatives weighed were Nebula
 * Grid's collapsible column groups and NatTable's; both are custom-drawn widgets from outside the release train, which
 * SWTBot cannot drive as tables, for views that need neither editing nor grouping. A native column with width 0 does
 * the job and keeps everything else as it was.
 *
 * <h2>How it behaves</h2>
 * Right-clicking the header shows a check item per column and <i>Show All Columns</i>; right-clicking a row still shows
 * the view's own menu, if it has one, because the header menu is swapped in only for a click on the header. A hidden
 * column has width 0 and cannot be resized, and shows again at the width it had. The last visible column cannot be
 * hidden. Which columns are hidden is kept by column title, per view, in this bundle's instance preferences, so a
 * renamed column simply shows again.
 */
public final class HideableColumns {

    /** The preference node the hidden columns are kept under, one key per view. */
    static final String NODE = "com.vellum.workbench.ui/hiddenColumns";

    private static final String WIDTH = "com.vellum.workbench.ui.HideableColumns.width";
    private static final String INSTALLED = "com.vellum.workbench.ui.HideableColumns";
    private static final String SEPARATOR = "\n";
    private static final int DEFAULT_WIDTH = 100;

    private final Composite control;
    private final String key;
    private final Menu headerMenu;
    private Menu bodyMenu;

    private HideableColumns(Composite control, String key) {
        this.control = control;
        this.key = key;
        this.headerMenu = new Menu(control.getShell(), SWT.POP_UP);
        headerMenu.addListener(SWT.Show, event -> fill());
        control.addListener(SWT.MenuDetect, this::menuDetected);
        control.addListener(SWT.Dispose, event -> headerMenu.dispose());
        control.setData(INSTALLED, this);
        for (String title : load(key)) {
            setVisible(title, false);
        }
    }

    /** Installs on {@code table}, keeping its hidden columns under {@code key}, usually the view's id. */
    public static HideableColumns install(Table table, String key) {
        return new HideableColumns(table, key);
    }

    /** Installs on {@code tree}, keeping its hidden columns under {@code key}, usually the view's id. */
    public static HideableColumns install(Tree tree, String key) {
        return new HideableColumns(tree, key);
    }

    /** What was installed on {@code control}; {@code null} when nothing was. */
    public static HideableColumns of(Composite control) {
        return control.getData(INSTALLED) instanceof HideableColumns installed ? installed : null;
    }

    /** The titles of the hidden columns, in column order. */
    public List<String> hidden() {
        List<String> hidden = new ArrayList<>();
        for (Item column : columns()) {
            if (!isVisible(column)) {
                hidden.add(column.getText());
            }
        }
        return hidden;
    }

    /**
     * Hides or shows the column titled {@code title}, and remembers it; false, changing nothing, when there is no such
     * column or it is the last one visible.
     */
    public boolean setVisible(String title, boolean visible) {
        Item column = column(title);
        if (column == null || isVisible(column) == visible) {
            return column != null;
        }
        if (!visible && visibleCount() == 1) {
            return false;
        }
        if (visible) {
            Object width = column.getData(WIDTH);
            setWidth(column, width instanceof Integer saved && saved > 0 ? saved : DEFAULT_WIDTH);
            setResizable(column, true);
        } else {
            column.setData(WIDTH, width(column));
            setWidth(column, 0);
            setResizable(column, false);
        }
        save();
        return true;
    }

    /** The menu a click on the header shows; for tests. */
    public Menu headerMenu() {
        return headerMenu;
    }

    /** A click on the header gets the column menu; a click anywhere else gets whatever menu the view set. */
    private void menuDetected(Event event) {
        Menu current = control.getMenu();
        if (current != headerMenu) {
            bodyMenu = current;
        }
        control.setMenu(onHeader(control.getDisplay().map(null, control, new Point(event.x, event.y)))
                ? headerMenu : bodyMenu);
    }

    private boolean onHeader(Point point) {
        Rectangle area = control.getClientArea();
        int headerHeight = control instanceof Table table
                ? table.getHeaderHeight() : ((Tree) control).getHeaderHeight();
        return area.y <= point.y && point.y < area.y + headerHeight;
    }

    private void fill() {
        for (MenuItem item : headerMenu.getItems()) {
            item.dispose();
        }
        boolean lastVisible = visibleCount() == 1;
        for (Item column : columns()) {
            MenuItem item = new MenuItem(headerMenu, SWT.CHECK);
            item.setText(column.getText());
            item.setSelection(isVisible(column));
            item.setEnabled(!(lastVisible && isVisible(column)));
            item.addListener(SWT.Selection, event -> setVisible(column.getText(), item.getSelection()));
        }
        new MenuItem(headerMenu, SWT.SEPARATOR);
        MenuItem all = new MenuItem(headerMenu, SWT.PUSH);
        all.setText("Show All Columns");
        all.setEnabled(!hidden().isEmpty());
        all.addListener(SWT.Selection, event -> hidden().forEach(title -> setVisible(title, true)));
    }

    private Item column(String title) {
        for (Item column : columns()) {
            if (column.getText().equals(title)) {
                return column;
            }
        }
        return null;
    }

    private List<Item> columns() {
        return Arrays.asList(control instanceof Table table ? table.getColumns() : ((Tree) control).getColumns());
    }

    private int visibleCount() {
        return (int) columns().stream().filter(HideableColumns::isVisible).count();
    }

    private static boolean isVisible(Item column) {
        return width(column) > 0;
    }

    private static int width(Item column) {
        return column instanceof TableColumn c ? c.getWidth() : ((TreeColumn) column).getWidth();
    }

    private static void setWidth(Item column, int width) {
        if (column instanceof TableColumn c) {
            c.setWidth(width);
        } else {
            ((TreeColumn) column).setWidth(width);
        }
    }

    private static void setResizable(Item column, boolean resizable) {
        if (column instanceof TableColumn c) {
            c.setResizable(resizable);
        } else {
            ((TreeColumn) column).setResizable(resizable);
        }
    }

    private void save() {
        IEclipsePreferences node = InstanceScope.INSTANCE.getNode(NODE);
        List<String> hidden = hidden();
        if (hidden.isEmpty()) {
            node.remove(key);
        } else {
            node.put(key, String.join(SEPARATOR, hidden));
        }
        try {
            node.flush();
        } catch (BackingStoreException notSaved) {
            // Kept for this session regardless; only the next one would show them again.
        }
    }

    /** The column titles hidden under {@code key}, as last saved. */
    static Set<String> load(String key) {
        String saved = InstanceScope.INSTANCE.getNode(NODE).get(key, "");
        Set<String> titles = new LinkedHashSet<>();
        for (String title : saved.split(SEPARATOR)) {
            if (!title.isEmpty()) {
                titles.add(title);
            }
        }
        return titles;
    }
}
