package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.clientkit.host.UiExecutor;
import java.util.function.Supplier;
import org.eclipse.swt.widgets.Display;

/**
 * The standalone SWT binding of the SDK's {@link UiExecutor} — the identical ~15 lines of the RCP {@code
 * DisplayUiExecutor}, with no workbench dependency. Hand it your editor's {@link Display}; every live subsystem
 * (auto-update, presence, sync-drain, connectivity) then marshals its UI work through it, and getting this one class
 * right is what makes threading correct across all nine features.
 *
 * <p>Compiled under the opt-in {@code swt} Maven profile, since SWT ships as a platform-specific fragment (see the
 * module pom). The default build stays SWT-free and headless-testable.
 */
public final class SwtUiExecutor implements UiExecutor {

    private final Display display;

    public SwtUiExecutor(Display display) {
        this.display = display;
    }

    @Override
    public void async(Runnable task) {
        if (display == null || display.isDisposed()) {
            return; // shutting down — drop, exactly as the workbench binding does
        }
        display.asyncExec(task);
    }

    @Override
    public <T> T sync(Supplier<T> task) {
        // Already on the loop (or headless/disposed) → run inline so syncExec can never deadlock.
        if (display == null || display.isDisposed() || Thread.currentThread() == display.getThread()) {
            return task.get();
        }
        Object[] box = new Object[1];
        display.syncExec(() -> box[0] = task.get());
        @SuppressWarnings("unchecked")
        T result = (T) box[0];
        return result;
    }
}
