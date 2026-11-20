package com.vellum.workbench.ui.providers;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.vellum.workbench.ui.services.PresenceService;
import java.util.List;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.viewers.IDecoration;
import org.eclipse.jface.viewers.ILightweightLabelDecorator;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.plugin.AbstractUIPlugin;

/**
 * Who else is in the Model Explorer's projects, models and folders: a person overlay on the row's icon and an "also here"
 * suffix naming them. A standard lightweight decorator, so a user can turn it off under Preferences ▸ General ▸
 * Appearance ▸ Label Decorations, like any other.
 *
 * <p><b>A row counts who is within it.</b> Editors announce the element selected in them, so a peer on a book inside a
 * library is shown on that library's model row, on each folder above it, and on the project row. What lies within what
 * is {@code PresenceService}'s rollup, computed on the UI thread, because a live model belongs to it.
 *
 * <p><b>It reads a snapshot and nothing else.</b> Eclipse runs lightweight decorators on its own decoration thread, and
 * a live model must not be read from there; {@link PresenceService#presenceIn} hands over a snapshot that thread may
 * read freely.
 *
 * <p><b>"Presence unavailable" is said on the project row</b> when the server has answered that it offers no presence,
 * so a quiet tree no longer means two different things.
 */
public final class PresenceDecorator extends LabelProvider implements ILightweightLabelDecorator {

    /** The decorator's id in {@code plugin.xml}. */
    public static final String ID = "com.vellum.workbench.ui.presenceDecorator";

    private static final ImageDescriptor OVERLAY =
            AbstractUIPlugin.imageDescriptorFromPlugin("com.vellum.workbench.ui", "icons/presence_ovr.svg");

    /** What the decorator reads; {@link PresenceService} is the one the workbench has. */
    public interface View {

        /** Who else is in {@code projectId} and within which of its structure nodes, or {@code null} for nobody. */
        PresenceService.ProjectPresence presenceIn(String projectId);

        /** Whether the server has answered that it offers no presence. */
        boolean isUnavailable();
    }

    /** What to add to one row: a suffix, and whether to put the overlay on its icon. */
    public record Decoration(String suffix, boolean overlay) {
    }

    @Override
    public void decorate(Object element, IDecoration decoration) {
        Decoration decided = decorationFor(element, PresenceService.get());
        if (decided == null) {
            return;
        }
        decoration.addSuffix(decided.suffix());
        if (decided.overlay() && OVERLAY != null) {
            decoration.addOverlay(OVERLAY, IDecoration.TOP_RIGHT);
        }
    }

    /** The decoration for {@code element}, or {@code null} for none. Free of SWT, so it is tested directly. */
    public static Decoration decorationFor(Object element, View view) {
        if (element instanceof ProjectSpaceView project) {
            if (!project.state().isOnServer()) {
                return null; // a local project has no presence
            }
            PresenceService.ProjectPresence presence = view.presenceIn(project.projectId());
            if (presence != null && !presence.peers().isEmpty()) {
                return alsoHere(presence.peers());
            }
            return view.isUnavailable() ? new Decoration("  · presence unavailable", false) : null;
        }
        if (element instanceof StructuredEntry entry && entry.project().state().isOnServer()) {
            PresenceService.ProjectPresence presence = view.presenceIn(entry.project().projectId());
            List<String> within = presence == null ? null : presence.within(entry.node().id());
            return within == null || within.isEmpty() ? null : alsoHere(within);
        }
        return null;
    }

    private static Decoration alsoHere(List<String> peers) {
        return new Decoration("  · also here: " + String.join(", ", peers), true);
    }

    /** Asks Eclipse to decorate every row again; a no-op outside a running workbench. On the UI thread. */
    public static void refresh() {
        if (PlatformUI.isWorkbenchRunning()) {
            PlatformUI.getWorkbench().getDecoratorManager().update(ID);
        }
    }
}
