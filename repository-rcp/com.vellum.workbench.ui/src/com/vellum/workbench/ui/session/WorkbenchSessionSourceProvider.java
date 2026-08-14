package com.vellum.workbench.ui.session;

import java.util.HashMap;
import java.util.Map;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.AbstractSourceProvider;
import org.eclipse.ui.ISources;
import org.eclipse.ui.services.IServiceLocator;

/**
 * Publishes the workbench's connection state as a core-expression variable ({@value #CONNECTED}) so command
 * {@code enabledWhen} expressions can grey out the connection-dependent actions (Commit, Update, Checkout, Share,
 * Delete, Compare, Disconnect) when no server is connected, and enable Connect only when it isn't — instead of every
 * action staying live and popping a "connect first" dialog. Tracks {@link WorkbenchSession#addSessionListener the
 * session} and re-fires on the UI thread (session changes may arrive off it).
 */
public final class WorkbenchSessionSourceProvider extends AbstractSourceProvider {

    /** Boolean variable: {@code true} while a {@link RepositorySession} is published. */
    public static final String CONNECTED = "com.vellum.workbench.connected";

    private final Runnable sessionListener = this::onSessionChanged;

    @Override
    public void initialize(IServiceLocator locator) {
        WorkbenchSession.addSessionListener(sessionListener);
    }

    @Override
    public void dispose() {
        WorkbenchSession.removeSessionListener(sessionListener);
    }

    @Override
    public String[] getProvidedSourceNames() {
        return new String[] {CONNECTED};
    }

    @Override
    public Map<String, Object> getCurrentState() {
        Map<String, Object> state = new HashMap<>(1);
        state.put(CONNECTED, connected());
        return state;
    }

    private void onSessionChanged() {
        Display display = Display.getDefault();
        if (display == null || display.isDisposed()) {
            fire();
        } else {
            display.asyncExec(this::fire);
        }
    }

    private void fire() {
        fireSourceChanged(ISources.WORKBENCH, CONNECTED, connected());
    }

    private static boolean connected() {
        return WorkbenchSession.repositorySession() != null;
    }
}
