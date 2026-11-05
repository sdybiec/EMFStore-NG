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
 * action staying live and popping a "connect first" dialog. Tracks the {@link WorkbenchContext session context} and
 * re-fires on the UI thread (session changes may arrive off it).
 *
 * <p>Injected over an SWT-free {@link WorkbenchContext} (ADR&nbsp;0011 phase 2): a test constructs it with its own
 * context, while the Eclipse framework instantiates it through the no-arg constructor and it binds the installed
 * context at {@link #initialize}.
 */
public final class WorkbenchSessionSourceProvider extends AbstractSourceProvider {

    /** Boolean variable: {@code true} while a {@link RepositorySession} is published. */
    public static final String CONNECTED = "com.vellum.workbench.connected";

    private final SessionListener sessionListener = this::onSessionChanged;
    private WorkbenchContext context;

    /** Framework constructor: the context is bound lazily from the installed one at {@link #initialize}. */
    public WorkbenchSessionSourceProvider() {
    }

    /** Injects the session context this provider observes (a test passes its own). */
    public WorkbenchSessionSourceProvider(WorkbenchContext context) {
        this.context = context;
    }

    @Override
    public void initialize(IServiceLocator locator) {
        context().addSessionListener(sessionListener);
    }

    @Override
    public void dispose() {
        if (context != null) {
            context.removeSessionListener(sessionListener);
        }
    }

    /** The bound context, resolved from the installed one on first use if the framework did not inject one. */
    private WorkbenchContext context() {
        if (context == null) {
            context = WorkbenchSession.current();
        }
        return context;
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

    private boolean connected() {
        return context().repositorySession() != null;
    }
}
