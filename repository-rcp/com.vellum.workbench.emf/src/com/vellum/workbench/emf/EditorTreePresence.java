package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceLocation;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.vellum.workbench.ui.services.PresenceService;
import java.util.List;
import java.util.TreeSet;
import org.eclipse.emf.common.ui.viewer.IViewerProvider;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.xmi.XMLResource;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.jface.viewers.Viewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeItem;
import com.vellum.workbench.ui.providers.WorkspaceViewEditor;

/**
 * Who else is on each element of a model editor's tree: "◂ alice" after the element a peer is on, and "alice inside"
 * on a collapsed row that holds it, so they can be found without expanding everything.
 *
 * <p><b>Painted on the tree, not put into its labels.</b> A generated EMF editor builds its own label provider, often
 * a decorating one, and the reflective editor builds another. Replacing either would mean knowing each one's shape and
 * taking over its fonts, colours and diagnostics. So this adds two listeners to the editor's SWT tree: one widens a
 * row by the width of its suffix, the other draws the suffix after the row's own text. The editor's labels are never
 * touched, and the same code serves every editor that offers its tree ({@link IViewerProvider}, which every generated
 * EMF editor implements and the reflective editor now does too).
 *
 * <p><b>Attached when an editor is active.</b> {@link EditorPresence} calls {@link #attachTo} with each part the
 * selection service reports, which includes a part becoming active and a multi-page editor turning to another page,
 * so each tree is decorated the first time it is shown. A tree is decorated once; its listeners go with it.
 *
 * <p><b>Redrawn on every presence refresh</b>, through the same listener the Collaborators view uses. Reads the model
 * only while painting, on the UI thread that owns it.
 */
public final class EditorTreePresence {

    /** Marks a decorated tree, and holds the project it shows. */
    static final String KEY = "com.vellum.workbench.emf.presenceProject";

    /**
     * On a row whose label the painter cut off with pinned names: {@code Boolean.TRUE}, set as each row is painted and
     * cleared when it no longer is. Public so a test can mark a row without peers to pin over it.
     */
    public static final String CUT = "com.vellum.workbench.emf.presenceCut";

    /** On a tree whose tooltip this class set, so it never clears a tooltip the editor set itself. */
    private static final String OWN_TIP = "com.vellum.workbench.emf.presenceTip";

    private EditorTreePresence() {
    }

    /** Decorates the tree {@code part} is showing, if it is a model editor's for a Vellum project. On the UI thread. */
    static void attachTo(Object part) {
        if (!(part instanceof IViewerProvider provider)) {
            return;
        }
        Viewer viewer = provider.getViewer();
        if (!(viewer instanceof TreeViewer treeViewer)) {
            return;
        }
        Tree tree = treeViewer.getTree();
        if (tree.isDisposed() || tree.getData(KEY) != null) {
            return;
        }
        String projectId = projectOf(part);
        if (projectId == null) {
            return;
        }
        tree.setData(KEY, projectId);
        Listener measure = event -> {
            String suffix = suffixOf((TreeItem) event.item, projectId);
            if (suffix != null) {
                event.width += event.gc.textExtent(suffix).x + GAP;
            }
        };
        Listener paint = event -> paint(event, projectId);
        tree.addListener(SWT.MeasureItem, measure);
        tree.addListener(SWT.PaintItem, paint);
        tree.addListener(SWT.MouseMove, event -> showFullLabel(tree, tree.getItem(new Point(event.x, event.y))));
        tree.addListener(SWT.MouseExit, event -> showFullLabel(tree, null));
    }

    /**
     * Over a row whose label was cut off by pinned names, the tree's tooltip is that row's full label; elsewhere it is
     * cleared, but only if this class set it. The ellipsis says the label was cut, and this is where to read the rest.
     */
    private static void showFullLabel(Tree tree, TreeItem item) {
        String full = item != null && !item.isDisposed() && Boolean.TRUE.equals(item.getData(CUT))
                ? item.getText() : null;
        boolean ours = Boolean.TRUE.equals(tree.getData(OWN_TIP));
        if (full != null) {
            if (!full.equals(tree.getToolTipText())) {
                tree.setToolTipText(full);
            }
            tree.setData(OWN_TIP, Boolean.TRUE);
        } else if (ours) {
            tree.setToolTipText(null);
            tree.setData(OWN_TIP, null);
        }
    }

    /** Whether {@code tree} carries the decoration: the wiring, for a test. */
    public static boolean isDecorating(Tree tree) {
        return tree != null && !tree.isDisposed() && tree.getData(KEY) != null;
    }

    /** Asks every decorated tree on {@code display} to paint again; on the UI thread. */
    static void redrawAll(org.eclipse.swt.widgets.Display display) {
        for (org.eclipse.swt.widgets.Shell shell : display.getShells()) {
            redraw(shell);
        }
    }

    private static void redraw(org.eclipse.swt.widgets.Control control) {
        if (control instanceof Tree tree && isDecorating(tree)) {
            tree.redraw();
        }
        if (control instanceof org.eclipse.swt.widgets.Composite composite) {
            for (org.eclipse.swt.widgets.Control child : composite.getChildren()) {
                redraw(child);
            }
        }
    }

    private static final int GAP = 8;
    private static final int MARGIN = 4;
    /** Before a pinned suffix: the label's tail is under it. */
    private static final String ELLIPSIS = "\u2026 ";

    private static void paint(Event event, String projectId) {
        TreeItem item = (TreeItem) event.item;
        String suffix = suffixOf(item, projectId);
        if (suffix == null) {
            item.setData(CUT, null);
            return;
        }
        // After the row's own text, measured here rather than read from the event: what the event's width covers
        // differs by platform (on GTK it is the label alone, and drawing back from its end overprinted the label).
        int textStart = item.getTextBounds(0).x;
        int textEnd = textStart + event.gc.textExtent(item.getText()).x;
        int width = event.gc.textExtent(suffix).x;
        int ellipsisWidth = event.gc.textExtent(ELLIPSIS).x;
        org.eclipse.swt.graphics.Rectangle visible = item.getParent().getClientArea();
        Placement placed = place(textStart, textEnd, width, ellipsisWidth, visible.x + visible.width);
        item.setData(CUT, placed.pinned() ? Boolean.TRUE : null);

        boolean selected = (event.detail & SWT.SELECTED) != 0;
        Color previousForeground = event.gc.getForeground();
        Color previousBackground = event.gc.getBackground();
        int height = event.gc.getFontMetrics().getHeight();
        int textY = event.y + Math.max(0, (event.height - height) / 2);
        if (placed.pinned()) {
            // Over the tail of a label too long to show: on the row's own background, so the label is cut off
            // rather than overprinted, and an ellipsis in the label's own colour says that it was.
            event.gc.setBackground(selected ? event.display.getSystemColor(SWT.COLOR_LIST_SELECTION)
                    : item.getBackground());
            event.gc.fillRectangle(placed.ellipsisX(), event.y, placed.x() - placed.ellipsisX() + width + MARGIN,
                    event.height);
            event.gc.setForeground(selected ? event.display.getSystemColor(SWT.COLOR_LIST_SELECTION_TEXT)
                    : item.getForeground());
            event.gc.drawText(ELLIPSIS, placed.ellipsisX(), textY, true);
        }
        // Link blue reads as "a person" on a plain row and vanishes on a selected one.
        event.gc.setForeground(event.display.getSystemColor(
                selected ? SWT.COLOR_LIST_SELECTION_TEXT : SWT.COLOR_LINK_FOREGROUND));
        event.gc.drawText(suffix, placed.x(), textY, true);
        event.gc.setForeground(previousForeground);
        event.gc.setBackground(previousBackground);
    }

    /**
     * Where a row's suffix goes: its x, whether it was pinned to the visible edge over the label's tail, and where the
     * ellipsis marking the cut goes ({@code -1} when nothing was cut).
     */
    public record Placement(int x, boolean pinned, int ellipsisX) {
    }

    /**
     * Where to draw a suffix {@code width} wide on a row whose text runs from {@code textStart} to {@code textEnd},
     * in a tree whose visible area ends at {@code visibleRight}. After the text when it fits. Otherwise pinned to the
     * visible edge, over the label's tail, because a suffix past the edge is one nobody sees: the generated editor's
     * resource row is labelled with its whole {@code vellum:} URI, which is wider than most editors. A pinned suffix
     * is preceded by an ellipsis {@code ellipsisWidth} wide, so the cut label reads as cut. The two are placed as one
     * block, never left of the row's own text, so in a tree too narrow even for the block it starts where the label
     * does.
     */
    public static Placement place(int textStart, int textEnd, int width, int ellipsisWidth, int visibleRight) {
        int after = textEnd + GAP;
        if (after + width <= visibleRight - MARGIN) {
            return new Placement(after, false, -1);
        }
        int block = Math.max(textStart, visibleRight - MARGIN - width - ellipsisWidth);
        return new Placement(block + ellipsisWidth, true, block);
    }

    private static String suffixOf(TreeItem item, String projectId) {
        if (item == null || item.isDisposed()) {
            return null;
        }
        Object element = unwrap(item.getData());
        if (!(element instanceof EObject) && !(element instanceof Resource)) {
            return null;
        }
        List<Presence> others = PresenceService.get().othersIn(projectId);
        if (others.isEmpty()) {
            return null;
        }
        return element instanceof Resource resource
                ? insideResource(resource, !item.getExpanded(), others)
                : suffixFor((EObject) element, !item.getExpanded(), others);
    }

    /**
     * A collapsed resource row, the top of a generated editor's tree: who is on anything in it. Expanded, its
     * elements' rows say it. {@code null} for nobody.
     */
    public static String insideResource(Resource resource, boolean collapsed, List<Presence> others) {
        if (!collapsed) {
            return null;
        }
        TreeSet<String> inside = new TreeSet<>();
        for (Presence peer : others) {
            ModelElementId at = peer.structureNode() == null ? null
                    : PresenceLocation.parse(peer.structureNode()).element();
            if (at != null && resource.getEObject(at.value()) != null) {
                inside.add(peer.username());
            }
        }
        return inside.isEmpty() ? null : String.join(", ", inside) + " inside";
    }

    /**
     * What to draw after {@code element}'s row, or {@code null}: the peers on it ("◂ alice, bob"), and, when
     * {@code collapsed}, the peers on anything it contains ("alice inside"). Free of SWT, so it is tested directly.
     */
    public static String suffixFor(EObject element, boolean collapsed, List<Presence> others) {
        Resource resource = element.eResource();
        if (!(resource instanceof XMLResource xml)) {
            return null;
        }
        String id = xml.getID(element);
        TreeSet<String> on = new TreeSet<>();
        TreeSet<String> inside = new TreeSet<>();
        for (Presence peer : others) {
            ModelElementId at = peer.structureNode() == null ? null
                    : PresenceLocation.parse(peer.structureNode()).element();
            if (at == null) {
                continue;
            }
            if (at.value().equals(id)) {
                on.add(peer.username());
            } else if (collapsed) {
                EObject target = resource.getEObject(at.value());
                if (target != null && target != element && EcoreUtil.isAncestor(element, target)) {
                    inside.add(peer.username());
                }
            }
        }
        inside.removeAll(on);
        StringBuilder suffix = new StringBuilder();
        if (!on.isEmpty()) {
            suffix.append("◂ ").append(String.join(", ", on));
        }
        if (!inside.isEmpty()) {
            suffix.append(suffix.length() == 0 ? "" : "; ").append(String.join(", ", inside)).append(" inside");
        }
        return suffix.length() == 0 ? null : suffix.toString();
    }

    private static Object unwrap(Object data) {
        Object unwrapped = AdapterFactoryEditingDomain.unwrap(data);
        return unwrapped instanceof FeatureMap.Entry entry ? entry.getValue() : unwrapped;
    }

    /** The Vellum project {@code part} edits: as it says, or as its resource's {@code vellum:} URI says. */
    private static String projectOf(Object part) {
        if (part instanceof WorkspaceViewEditor editor && editor.editingProjectId() != null) {
            return editor.editingProjectId();
        }
        if (part instanceof IEditingDomainProvider provider && provider.getEditingDomain() != null) {
            for (Resource resource : provider.getEditingDomain().getResourceSet().getResources()) {
                if (VellumModelUri.isVellumUri(resource.getURI())) {
                    return VellumModelUri.parse(resource.getURI()).projectId();
                }
            }
        }
        return null;
    }
}
