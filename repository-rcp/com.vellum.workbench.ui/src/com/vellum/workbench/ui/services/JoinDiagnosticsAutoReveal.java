package com.vellum.workbench.ui.services;

import com.vellum.workbench.ui.JoinDiagnosticsView;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;

/**
 * Brings the {@link JoinDiagnosticsView} to the front the first time a feature-join declaration misfires (ADR 0009
 * Tier A), so a mis-declared convergence is noticed without the user having to open the view. Reveals <b>once per
 * episode</b> — on the empty&nbsp;→&nbsp;non-empty transition of {@link ConflictPolicyService#joinMisfires()} — and
 * re-arms only after the log is cleared, so a burst of misfires (or every subsequent sync) does not keep popping the
 * view.
 *
 * <p>The view is <em>activated</em> ({@link IWorkbenchPage#VIEW_ACTIVATE}): it is brought to the front and given focus
 * so a misfire is unmissable. (A misfire is typically recorded during a background auto-update, so this can move focus
 * away from an editor; that is the intended, once-per-episode interruption.) Misfires are notified off the UI thread,
 * so the reveal is marshalled onto the display.
 */
public final class JoinDiagnosticsAutoReveal {

    private static final JoinDiagnosticsAutoReveal INSTANCE = new JoinDiagnosticsAutoReveal();

    public static JoinDiagnosticsAutoReveal get() {
        return INSTANCE;
    }

    private AutoCloseable subscription;
    private boolean revealedThisEpisode;

    private JoinDiagnosticsAutoReveal() {
    }

    /** Subscribe to misfire changes. Idempotent — a second call is a no-op. Call from {@code postStartup}. */
    public synchronized void start() {
        if (subscription == null) {
            subscription = ConflictPolicyService.get().addMisfireListener(this::onMisfireChange);
        }
    }

    /** Unsubscribe. Call from {@code preShutdown}. */
    public synchronized void shutdown() {
        if (subscription != null) {
            try {
                subscription.close();
            } catch (Exception ignored) {
                // best-effort unsubscribe
            }
            subscription = null;
        }
    }

    // Synchronized so the check-and-set of revealedThisEpisode is atomic even if two merges misfire concurrently.
    private synchronized void onMisfireChange() {
        if (ConflictPolicyService.get().joinMisfires().isEmpty()) {
            revealedThisEpisode = false; // cleared — allow a fresh reveal when the next misfire lands
            return;
        }
        if (revealedThisEpisode) {
            return; // already surfaced this episode — do not keep popping the view
        }
        revealedThisEpisode = true;
        revealOnUiThread();
    }

    private static void revealOnUiThread() {
        Display.getDefault().asyncExec(() -> {
            IWorkbench workbench = PlatformUI.getWorkbench();
            if (workbench == null || workbench.isClosing()) {
                return;
            }
            IWorkbenchWindow window = workbench.getActiveWorkbenchWindow();
            IWorkbenchPage page = window == null ? null : window.getActivePage();
            if (page == null) {
                return;
            }
            try {
                page.showView(JoinDiagnosticsView.ID, null, IWorkbenchPage.VIEW_ACTIVATE);
            } catch (PartInitException cannotReveal) {
                // The misfire is still recorded (view + log); a failed reveal is not worth interrupting the user.
            }
        });
    }
}
