package com.humanfactor.emf.repository.clientkit.host;

import java.util.function.Supplier;

/**
 * <b>The old name for {@link com.vellum.ui.host.DirectUiExecutor}, kept so nothing published breaks.</b> New
 * code names the other one; see {@link UiExecutor} for why the pair moved (ADR&nbsp;0020 step 6) and what a
 * deprecated old name can and cannot do about it.
 *
 * <p><b>It forwards rather than re-implementing, and that is deliberate for four lines.</b> Running the two
 * tasks inline here instead would be two statements and obviously correct today — and would be a second
 * implementation of the headless binding, which nothing compares to the first. Forwarding means there is one
 * run-inline binding and this is a name for it, so a change to what <i>headless</i> means reaches both.
 *
 * @deprecated use {@link com.vellum.ui.host.DirectUiExecutor}.
 */
@Deprecated(since = "0.2.3")
public final class DirectUiExecutor implements UiExecutor {

    private final com.vellum.ui.host.DirectUiExecutor delegate = new com.vellum.ui.host.DirectUiExecutor();

    @Override
    public void async(Runnable task) {
        delegate.async(task);
    }

    @Override
    public <T> T sync(Supplier<T> task) {
        return delegate.sync(task);
    }
}
