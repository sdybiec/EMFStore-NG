package com.vellum.workbench.app;

import com.humanfactor.emf.repository.clientkit.net.ConnectionStatus;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor;
import com.humanfactor.emf.repository.clientkit.session.ClientSession;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.SessionListener;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.jface.action.ContributionItem;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CLabel;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;

/**
 * The workbench status-bar connectivity/session indicator (ADR&nbsp;0006, Phase&nbsp;1). It renders the single
 * {@link ConnectionStatus} derived from the current connection's {@link ClientSession} and {@link ConnectivityMonitor}
 * — <em>Online</em>, <em>Offline</em>, <em>Reconnecting…</em>, <em>Session expired</em>, or <em>Not connected</em> —
 * so an idle expiry or a dropped server shows as a badge instead of surfacing as an unrelated error (the class of bug
 * the Phase-0 fixes chased). The derivation is the kit's pure {@code ConnectionStatus.of}; this item only observes and
 * paints.
 *
 * <p>It re-binds as connections come and go ({@link WorkbenchSession#addSessionListener}) and updates live from the
 * two state machines' listeners. Every listener may fire off the UI thread, so each update is marshalled onto the
 * display; a disposed control short-circuits.
 */
public final class ConnectionStatusItem extends ContributionItem {

    private static final String ID = "com.vellum.workbench.connectionStatus";

    private CLabel label;
    private final SessionListener sessionListener = this::onStateChangedAsync;
    private AutoCloseable clientSessionSubscription;
    private AutoCloseable connectivitySubscription;

    public ConnectionStatusItem() {
        super(ID);
    }

    @Override
    public void fill(Composite parent) {
        label = new CLabel(parent, SWT.NONE);
        WorkbenchSession.addSessionListener(sessionListener);
        rebind();
        repaint();
    }

    /** A connection appeared or went away: subscribe to the new connection's state machines and repaint. */
    private void onStateChangedAsync() {
        runOnUi(() -> {
            rebind();
            repaint();
        });
    }

    /** Drop any previous subscriptions and, if connected, subscribe to the current session + connectivity monitor. */
    private void rebind() {
        close(clientSessionSubscription);
        close(connectivitySubscription);
        clientSessionSubscription = null;
        connectivitySubscription = null;

        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            return;
        }
        ClientSession clientSession = session.clientSession();
        if (clientSession != null) {
            clientSessionSubscription = clientSession.addListener(state -> repaintAsync());
        }
        ConnectivityMonitor connectivity = session.connectivity();
        if (connectivity != null) {
            connectivitySubscription = connectivity.addListener(state -> repaintAsync());
        }
    }

    private void repaintAsync() {
        runOnUi(this::repaint);
    }

    /**
     * Compute and paint the current status. Runs on the UI thread; no-op if the control is gone.
     *
     * <p>Named {@code repaint}, not {@code update}: {@link ContributionItem#update()} is a {@code public} framework
     * hook, so a {@code private void update()} here would illegally narrow its visibility.
     */
    private void repaint() {
        if (label == null || label.isDisposed()) {
            return;
        }
        ClientSession clientSession = WorkbenchSession.clientSession();
        ConnectivityMonitor monitor = WorkbenchSession.connectivityMonitor();
        ConnectionStatus status = ConnectionStatus.of(
                clientSession == null ? null : clientSession.state(),
                monitor == null ? null : monitor.state());

        label.setText("● " + status.label()); // ● + text
        label.setForeground(label.getDisplay().getSystemColor(colorFor(status.severity())));
        label.setToolTipText(tooltip(clientSession));
        label.getParent().layout(); // the text width changes with the status
    }

    private static String tooltip(ClientSession clientSession) {
        if (clientSession == null) {
            return "Not connected to a Vellum server";
        }
        String who = clientSession.username().map(user -> " as " + user).orElse("");
        return "Connected to '" + clientSession.serverId() + "'" + who;
    }

    private static int colorFor(ConnectionStatus.Severity severity) {
        return switch (severity) {
            case OK -> SWT.COLOR_DARK_GREEN;
            case WARN -> SWT.COLOR_DARK_YELLOW;
            case ERROR -> SWT.COLOR_RED;
            case NEUTRAL -> SWT.COLOR_DARK_GRAY;
        };
    }

    @Override
    public void dispose() {
        WorkbenchSession.removeSessionListener(sessionListener);
        close(clientSessionSubscription);
        close(connectivitySubscription);
        clientSessionSubscription = null;
        connectivitySubscription = null;
        super.dispose();
    }

    private void runOnUi(Runnable action) {
        if (label == null || label.isDisposed()) {
            return;
        }
        Display display = label.getDisplay();
        if (display.getThread() == Thread.currentThread()) {
            action.run();
        } else {
            display.asyncExec(() -> {
                if (label != null && !label.isDisposed()) {
                    action.run();
                }
            });
        }
    }

    private static void close(AutoCloseable subscription) {
        if (subscription != null) {
            try {
                subscription.close();
            } catch (Exception ignored) {
                // removing a listener never fails meaningfully
            }
        }
    }
}
