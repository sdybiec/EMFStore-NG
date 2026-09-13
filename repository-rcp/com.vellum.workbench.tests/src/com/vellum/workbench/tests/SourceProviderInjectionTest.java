package com.vellum.workbench.tests;

import com.humanfactor.emf.repository.clientkit.session.ClientSession;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchContext;
import com.vellum.workbench.ui.session.WorkbenchSessionSourceProvider;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * Proves {@link WorkbenchSessionSourceProvider} observes its injected {@link WorkbenchContext} (ADR 0011 phase 2)
 * rather than a process-wide static: the {@code com.vellum.workbench.connected} variable follows the context it was
 * constructed with, and an unrelated context's session changes do not move it.
 */
public final class SourceProviderInjectionTest {

    private static RepositorySession session(String id) {
        return new RepositorySession(null, null, null, null, new ClientSession(id), null, null);
    }

    private static Object connected(WorkbenchSessionSourceProvider provider) {
        return provider.getCurrentState().get(WorkbenchSessionSourceProvider.CONNECTED);
    }

    @Test
    public void connectedVariableFollowsTheInjectedContext() {
        WorkbenchContext tracked = new WorkbenchContext();
        WorkbenchContext unrelated = new WorkbenchContext();
        WorkbenchSessionSourceProvider provider = new WorkbenchSessionSourceProvider(tracked);
        provider.initialize(null); // binds the session listener to the injected context

        try {
            assertEquals(Boolean.FALSE, connected(provider)); // nothing connected yet

            unrelated.setRepositorySession(session("other")); // a different context connecting...
            assertEquals(Boolean.FALSE, connected(provider));  // ...must not move this provider

            tracked.setRepositorySession(session("mine"));     // the tracked context connects
            assertEquals(Boolean.TRUE, connected(provider));

            tracked.setRepositorySession(null);                // and disconnects
            assertEquals(Boolean.FALSE, connected(provider));
        } finally {
            provider.dispose();
        }
    }
}
