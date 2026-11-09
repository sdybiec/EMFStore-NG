package com.vellum.ui.host;

import java.util.function.Supplier;

/**
 * The single-writer serializing-executor seam the SDK's realtime / sync managers hop model-mutating work onto
 * (ADR&nbsp;0006 threading contract; ADR&nbsp;0011). It is deliberately toolkit-free: an {@code AutoUpdateManager} or
 * {@code OutboxPusher} runs its update / drain through this seam so it serializes with editing, without ever naming a
 * UI toolkit. A GUI integrator binds it to its own loop (the RCP workbench binds SWT's {@code Display}); a headless
 * embedder or test binds {@link DirectUiExecutor} (run-inline).
 *
 * <h2>Why this is in its own bundle and not in the client kit</h2>
 * It was declared in the client kit's {@code clientkit.host} package for as long as it has existed, and it is
 * still reachable under that name — as a <b>deprecated sub-interface</b> of this one, because Java has no type
 * aliasing and an old name cannot re-export a new type. The move is ADR&nbsp;0020 step 6 and it is about the name
 * rather than the code: an embedder's architecture rule permitted {@code com.humanfactor.emf.repository..} in
 * exactly the two of their packages that own persistence, which made this seam — and the
 * {@link OneReadAtATime} that takes it — unadoptable for saying <i>repository</i>. Nothing in this interface
 * changed; where it is declared did.
 *
 * <p>What the old sub-interface does and does not buy is worth knowing before relying on it. An external class
 * that {@code implements} the old name keeps compiling and stays assignable here, and a caller handing an
 * old-typed instance to a new API is fine, because {@code UiExecutor} declares <b>two</b> abstract methods and is
 * therefore not a functional interface — there is no lambda-compatibility question. The break is one-directional
 * and narrow: an external API whose <em>own parameter</em> is typed to the old name cannot be handed an
 * instance that implements only this one.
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
