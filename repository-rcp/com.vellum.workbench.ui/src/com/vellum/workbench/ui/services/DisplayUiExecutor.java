package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.clientkit.host.UiExecutor;
import java.util.function.Supplier;
import org.eclipse.swt.widgets.Display;

/**
 * The SWT binding of the SDK's {@link UiExecutor} — the one place the auto-update / sync-drain machinery touches
 * {@code Display}.
 * {@link #sync} marshals through {@code syncExec} (running inline when already on the display thread, so it never
 * deadlocks), and {@link #async} through {@code asyncExec}; both no-op safely when the display is gone (shutdown).
 */
public final class DisplayUiExecutor implements UiExecutor {

    @Override
    public void async(Runnable task) {
        Display display = display();
        if (display == null || display.isDisposed()) {
            return; // no live loop to marshal onto (shutting down) — drop, as the workbench always has
        }
        display.asyncExec(task);
    }

    @Override
    public <T> T sync(Supplier<T> task) {
        Display display = display();
        if (display == null || display.isDisposed() || Thread.currentThread() == display.getThread()) {
            return task.get(); // already on the loop, or headless/disposed — run inline (no deadlock)
        }
        Object[] box = new Object[1];
        display.syncExec(() -> box[0] = task.get());
        @SuppressWarnings("unchecked")
        T result = (T) box[0];
        return result;
    }

    private static Display display() {
        Display current = Display.getCurrent();
        return current != null ? current : Display.getDefault();
    }
}
