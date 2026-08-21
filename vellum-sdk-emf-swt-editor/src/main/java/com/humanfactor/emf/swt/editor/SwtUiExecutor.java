package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.clientkit.host.UiExecutor;
import java.util.function.Supplier;
import org.eclipse.swt.widgets.Display;

/**
 * SKETCH — the standalone SWT binding of the SDK's {@link UiExecutor}.
 *
 * <p>Every live subsystem in the kit (auto-update, presence, sync-drain, connectivity) calls back off its own thread
 * and funnels UI work through a {@link UiExecutor}. In the RCP workbench that binding is {@code DisplayUiExecutor};
 * this is the identical ~15 lines with no workbench dependency — hand it your editor's {@link Display}. Getting this
 * one class right is what makes threading correct across all nine features.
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
