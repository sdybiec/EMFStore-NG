package com.vellum.workbench.ui.services;

import java.util.function.Supplier;

/**
 * The single-writer serializing-executor seam the session-following services hop work onto (ADR&nbsp;0011 phase 2;
 * ADR&nbsp;0006 threading contract). It is deliberately SWT-free: an {@link AutoUpdater}/{@code SyncEngine} runs its
 * model-mutating update or drain through this seam so it serializes with editing, without the service body ever naming
 * {@code Display}. The workbench binds {@link DisplayUiExecutor}; a headless embedder or test binds
 * {@link DirectUiExecutor} (run-inline), and the SDK will bind the integrator's own loop.
 */
public interface UiExecutor {

    /**
     * Run {@code task} on the UI loop without waiting for it. Fire-and-forget: an implementation with no live loop may
     * drop it (the workbench binding does, when the display is gone), and a headless binding runs it inline.
     */
    void async(Runnable task);

    /**
     * Run {@code task} on the UI loop, serialized with editing, and return its result. Runs inline when already on the
     * loop (or headless), so it is safe to call from either side of the boundary without deadlock.
     */
    <T> T sync(Supplier<T> task);
}
