package com.vellum.workbench.tests;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.NameResolver;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.UpdatePreview;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.rcp.ui.changetree.ChangeTreeSettings;
import com.vellum.rcp.ui.dialogs.CommitDialog;
import com.vellum.workbench.ui.dialogs.UpdateDialog;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.junit.Test;

/**
 * <b>The Commit and Update dialogs show the hint they are given, above the changes, and nothing when there is none.</b>
 * What the hint says is {@code PresenceHintsTest}'s; this is that the line reaches the dialog.
 */
public final class TheChangeDialogsShowAHintTest {

    private static final String HINT = "alice is working in Shelf/One right now, which these changes touch.";
    private static final List<AbstractOperation> CHANGES =
            List.of(new AttributeOperation(ModelElementId.fromString("b2"), "title", "Old", "New"));

    /** A gateway with one pending change and nothing behind it: the dialogs only preview. */
    private static final SyncGateway GATEWAY = new StubSyncGateway() {
        @Override public List<AbstractOperation> pendingCanonized() {
            return CHANGES;
        }
    };

    @Test
    public void theCommitDialogShowsItsHint() {
        assertTrue("the hint is not in the Commit dialog", shows(shell -> new CommitDialog(shell,
                new CommitViewModel("p1", GATEWAY), "Commit Changes", ChangeTreeSettings.defaults(), HINT)));
        assertFalse(shows(shell -> new CommitDialog(shell, new CommitViewModel("p1", GATEWAY), "Commit Changes",
                ChangeTreeSettings.defaults())));
    }

    @Test
    public void theUpdateDialogShowsItsHint() {
        UpdatePreview preview = new UpdatePreview(VersionId.of("v1"), VersionId.of("v2"), CHANGES, 1);
        assertTrue("the hint is not in the Update dialog",
                shows(shell -> new UpdateDialog(shell, preview, NameResolver.byId(), HINT)));
        assertFalse(shows(shell -> new UpdateDialog(shell, preview, NameResolver.byId())));
    }

    private interface DialogFactory {
        Window create(Shell shell);
    }

    /** Builds the dialog's contents without opening it, and reports whether a label reads {@link #HINT}. */
    private static boolean shows(DialogFactory factory) {
        AtomicBoolean found = new AtomicBoolean();
        Display.getDefault().syncExec(() -> {
            Window dialog = factory.create(Display.getDefault().getActiveShell());
            dialog.create();
            try {
                found.set(contains(dialog.getShell(), HINT));
            } finally {
                dialog.close();
            }
        });
        return found.get();
    }

    private static boolean contains(Control control, String text) {
        if (control instanceof Label label && text.equals(label.getText())) {
            return true;
        }
        if (control instanceof Composite composite) {
            for (Control child : composite.getChildren()) {
                if (contains(child, text)) {
                    return true;
                }
            }
        }
        return false;
    }
}
