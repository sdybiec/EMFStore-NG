package com.vellum.workbench.ui.services;

import java.util.function.Supplier;

/**
 * The headless binding of {@link UiExecutor}: runs every task inline on the calling thread. For a non-UI embedder
 * (or a test) that has no display loop and drives the services from a single thread of its own.
 */
public final class DirectUiExecutor implements UiExecutor {

    @Override
    public void async(Runnable task) {
        task.run();
    }

    @Override
    public <T> T sync(Supplier<T> task) {
        return task.get();
    }
}
