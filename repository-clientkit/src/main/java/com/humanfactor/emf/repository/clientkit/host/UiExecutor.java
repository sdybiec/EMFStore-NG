package com.humanfactor.emf.repository.clientkit.host;

import java.util.function.Supplier;

/**
 * The single-writer serializing-executor seam the SDK's realtime / sync managers hop model-mutating work onto
 * (ADR&nbsp;0006 threading contract; ADR&nbsp;0011). It is deliberately toolkit-free: an {@code AutoUpdateManager} or
 * {@code OutboxPusher} runs its update / drain through this seam so it serializes with editing, without ever naming a
 * UI toolkit. A GUI integrator binds it to its own loop (the RCP workbench binds SWT's {@code Display}); a headless
 * embedder or test binds {@link DirectUiExecutor} (run-inline).
 */
public interface UiExecutor {

    /**
     * Run {@code task} on the writer loop without waiting for it. Fire-and-forget: an implementation with no live loop
     * may drop it (a GUI binding does, when its loop is gone), and a headless binding runs it inline.
     */
    void async(Runnable task);

    /**
     * Run {@code task} on the writer loop, serialized with editing, and return its result. Runs inline when already on
     * the loop (or headless), so it is safe to call from either side of the boundary without deadlock.
     */
    <T> T sync(Supplier<T> task);
}
