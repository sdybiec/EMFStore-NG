package com.vellum.workbench.app;

import java.util.HashMap;
import java.util.Map;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.AbstractSourceProvider;
import org.eclipse.ui.ISources;
import org.eclipse.ui.services.IServiceLocator;

/**
 * Publishes the bundled Local Vellum's state as two core-expression variables so the Start / Stop command
 * {@code enabledWhen} expressions reflect reality instead of both staying live and popping an "already running" /
 * "not running" dialog:
 *
 * <ul>
 *   <li>{@value #SERVER_BUSY} — running <em>or</em> mid-launch; Start is enabled only when this is false, so a
 *       second Start cannot fire during the start job's readiness wait;</li>
 *   <li>{@value #SERVER_RUNNING} — fully running; Stop is enabled only when this is true.</li>
 * </ul>
 *
 * Tracks {@link LocalServer#addListener the server state} and re-fires on the UI thread (the start job and the
 * shutdown hook change it off the UI thread).
 */
public final class LocalServerSourceProvider extends AbstractSourceProvider {

    /** Boolean variable: {@code true} while the bundled Local Vellum child JVM is running. */
    public static final String SERVER_RUNNING = "com.vellum.workbench.app.serverRunning";

    /** Boolean variable: {@code true} while the server is running or a launch is in progress. */
    public static final String SERVER_BUSY = "com.vellum.workbench.app.serverBusy";

    private final Runnable serverListener = this::onServerChanged;

    @Override
    public void initialize(IServiceLocator locator) {
        LocalServer.addListener(serverListener);
    }

    @Override
    public void dispose() {
        LocalServer.removeListener(serverListener);
    }

    @Override
    public String[] getProvidedSourceNames() {
        return new String[] {SERVER_RUNNING, SERVER_BUSY};
    }

    @Override
    public Map<String, Object> getCurrentState() {
        Map<String, Object> state = new HashMap<>(2);
        state.put(SERVER_RUNNING, LocalServer.isRunning());
        state.put(SERVER_BUSY, LocalServer.isBusy());
        return state;
    }

    private void onServerChanged() {
        Display display = Display.getDefault();
        if (display == null || display.isDisposed()) {
            fire();
        } else {
            display.asyncExec(this::fire);
        }
    }

    private void fire() {
        Map<String, Object> state = getCurrentState();
        fireSourceChanged(ISources.WORKBENCH, state);
    }
}
