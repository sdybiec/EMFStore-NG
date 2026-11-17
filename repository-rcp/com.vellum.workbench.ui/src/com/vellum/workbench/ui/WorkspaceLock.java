package com.vellum.workbench.ui;

import com.vellum.workbench.ui.logging.PlatformLog;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Path;
import java.util.Optional;
import org.eclipse.osgi.service.datalocation.Location;

/**
 * Takes the workspace (the Eclipse instance area) for this process, so a second running instance cannot share it.
 *
 * <h2>Why a Vellum application has to do this itself</h2>
 * The Eclipse IDE locks its workspace in {@code IDEApplication}. An RCP application that supplies its own
 * {@code IApplication} inherits none of that, and until this class neither Vellum application locked anything.
 * Both products also set a fixed default workspace, {@code @user.home/.vellum-workbench/workspace} and
 * {@code @user.home/.vellum-model-editor/workspace}. So two copies of the same product started without
 * {@code -data} silently shared one workspace: its {@code .metadata}, the Local Vellum server's H2 database, and
 * that server's run-record. The run-record is persistent, so the second copy's startup reconcile would
 * <b>adopt</b> the first copy's live server, connecting to it as its own while the first still believed it owned
 * the server. That was found while diagnosing an unrelated connection failure between two workbenches on one
 * Windows machine. Those two had separate workspaces, so it was not that failure's cause, but nothing would have
 * stopped the next person from launching twice.
 *
 * <p>The behaviour follows the IDE's: the lock is taken before the workbench is created, a second instance
 * refuses with a dialog naming the workspace and the way out ({@code -data}), and the lock is released when the
 * workbench returns, so a restart can take it again. Equinox's own switch still works for a filesystem that cannot
 * lock: {@code -Dosgi.locking=none} makes {@link Location#lock()} succeed without locking.
 */
public final class WorkspaceLock {

    private static final PlatformLog LOG = PlatformLog.forClass(WorkspaceLock.class);

    /** Why this process may not use its workspace, worded for the error dialog it is shown in. */
    public record Refusal(String title, String message) {
    }

    private WorkspaceLock() {
    }

    /**
     * Locks {@code instance} for this process.
     *
     * @return empty when this process may go on, either because it now holds the lock or because there is
     *         nothing to lock ({@code -data @none}, or a read-only location); otherwise why it may not
     */
    public static Optional<Refusal> acquire(Location instance) {
        if (instance == null || instance.isReadOnly()) {
            return Optional.empty();
        }
        // getURL() applies osgi.instance.area.default when no -data was given, which is the case this exists for:
        // both products start from that default unless told otherwise.
        URL url = instance.getURL();
        if (url == null) {
            return Optional.empty();
        }
        String where = describe(url);
        try {
            if (instance.lock()) {
                return Optional.empty();
            }
        } catch (IOException cannotLock) {
            LOG.warn("Could not lock the workspace " + where, cannotLock);
            return Optional.of(new Refusal("Workspace cannot be locked",
                    "The workspace could not be locked:\n\n  " + where + "\n\n" + cannotLock.getMessage()
                            + "\n\nIf this filesystem does not support locking, start with -Dosgi.locking=none, "
                            + "and make sure no other instance uses the same workspace."));
        }
        LOG.warn("Refused to start: the workspace " + where + " is locked by another running instance");
        return Optional.of(new Refusal("Workspace in use",
                "This workspace is already in use by another running instance:\n\n  " + where + "\n\n"
                        + "Two instances cannot share a workspace: they would share its settings, the Local "
                        + "Vellum server's database, and the record of which server is running. Close the other "
                        + "instance, or start this one with its own workspace:\n\n  -data <another folder>"));
    }

    /** Releases the lock {@link #acquire} took, if any, so a restart of this process can take it again. */
    public static void release(Location instance) {
        if (instance != null) {
            instance.release();
        }
    }

    private static String describe(URL url) {
        Path path = PlatformLocations.toPath(url);
        return path != null ? path.toString() : url.toString();
    }
}
