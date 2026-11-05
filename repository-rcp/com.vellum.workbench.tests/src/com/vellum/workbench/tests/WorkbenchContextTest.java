package com.vellum.workbench.tests;

import com.humanfactor.emf.repository.clientkit.session.ClientSession;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.SessionListener;
import com.vellum.workbench.ui.session.WorkbenchContext;
import com.vellum.workbench.ui.session.WorkbenchSession;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit coverage for the de-static-ed {@link WorkbenchContext} (ADR 0011 phase 2) and the thin
 * {@link WorkbenchSession} locator over it. Constructs contexts directly — no workbench, no SWT — proving the
 * former god-singleton's state and behaviour are now an ordinary injectable object.
 */
public final class WorkbenchContextTest {

    /** A session distinguished by its {@link ClientSession} id, so record-equality treats each as distinct. */
    private static RepositorySession session(String id) {
        return new RepositorySession(null, null, null, null, new ClientSession(id), null, null);
    }

    /**
     * The context the live workbench (and its open SWTBot-driven views) is bound to. These tests share one product
     * JVM with the SWTBot UI tests, and the Model Explorer / History views register their session listeners on — and
     * cache the workspace of — whatever {@link WorkbenchContext} was installed when they were created. Swapping that
     * process-wide context out from under them (as {@code install}/{@code reset} do) strands those open views on an
     * abandoned context: they stop seeing the workspace the live tests publish and their trees go empty. So we snapshot
     * the ambient context here and restore it in {@code @After}, leaving the shared locator exactly as we found it.
     */
    private WorkbenchContext ambient;

    @Before
    public void snapshotAmbientContext() {
        ambient = WorkbenchSession.current();
    }

    @After
    public void restoreAmbientContext() {
        // Reinstall the context the live views are bound to, rather than nulling it (reset()) and letting the next
        // access lazily create a *different* one that those views never observe.
        WorkbenchSession.install(ambient);
    }

    @Test
    public void registryTracksActiveSessionAndOrder() {
        WorkbenchContext ctx = new WorkbenchContext();
        RepositorySession a = session("A");
        RepositorySession b = session("B");

        ctx.addRepositorySession(a);
        ctx.addRepositorySession(b);
        assertEquals(2, ctx.repositorySessions().size());
        assertSame(b, ctx.repositorySession());               // last added is active
        assertEquals(a, ctx.repositorySessions().get(0));     // insertion order preserved

        ctx.removeRepositorySession(b);
        assertSame(a, ctx.repositorySession());               // active falls back to the last remaining
        ctx.removeRepositorySession(a);
        assertNull(ctx.repositorySession());                  // none left → no active session
        assertTrue(ctx.repositorySessions().isEmpty());
    }

    @Test
    public void setRepositorySessionReplacesTheRegistry() {
        WorkbenchContext ctx = new WorkbenchContext();
        ctx.addRepositorySession(session("A"));
        ctx.addRepositorySession(session("B"));

        RepositorySession only = session("C");
        ctx.setRepositorySession(only);
        assertEquals(1, ctx.repositorySessions().size());
        assertSame(only, ctx.repositorySession());

        ctx.setRepositorySession(null);
        assertNull(ctx.repositorySession());
        assertTrue(ctx.repositorySessions().isEmpty());
    }

    @Test
    public void derivedAccessorsFollowTheActiveSession() {
        WorkbenchContext ctx = new WorkbenchContext();
        assertNull(ctx.clientSession());                      // nothing connected
        assertNull(ctx.connectivityMonitor());

        RepositorySession a = session("A");
        ctx.setRepositorySession(a);
        assertSame(a.clientSession(), ctx.clientSession());   // derives from the active session
        assertNull(ctx.connectivityMonitor());                // this fixture has no monitor
    }

    @Test
    public void listenersFireOnSessionAndModelChangesAndCanDetach() {
        WorkbenchContext ctx = new WorkbenchContext();
        AtomicInteger fired = new AtomicInteger();
        SessionListener listener = fired::incrementAndGet;

        ctx.addSessionListener(listener);
        ctx.setWorkspaceView(null);                          // model publish notifies
        ctx.setRepositorySession(session("A"));               // session publish notifies
        ctx.removeRepositorySession(ctx.repositorySession()); // session clear notifies
        assertEquals(3, fired.get());

        ctx.removeSessionListener(listener);
        ctx.setRepositorySession(session("B"));
        assertEquals(3, fired.get());                         // no longer observed
    }

    @Test
    public void twoContextsAreIsolated() {
        WorkbenchContext one = new WorkbenchContext();
        WorkbenchContext two = new WorkbenchContext();
        AtomicInteger onOne = new AtomicInteger();
        one.addSessionListener(onOne::incrementAndGet);

        two.setRepositorySession(session("A"));               // mutating `two`...
        assertNull(one.repositorySession());                  // ...leaves `one` untouched
        assertEquals(0, onOne.get());                         // and does not fire one's listener
    }

    @Test
    public void tracedRunsTheActionOnceAndReturnsItWithNoRecorder() {
        WorkbenchContext ctx = new WorkbenchContext();
        AtomicInteger calls = new AtomicInteger();

        int result = ctx.traced("op", "proj", () -> {
            calls.incrementAndGet();
            return 42;
        }, r -> String.valueOf(r));
        assertEquals(42, result);

        String versioned = ctx.tracedVersioned("op", "proj", "v0",
                () -> "value", r -> r, r -> "v1");
        assertEquals("value", versioned);
        assertEquals(1, calls.get());                         // no diagnostics recorder installed → run once, unwrapped
    }

    @Test
    public void locatorInstallsCurrentAndReset() {
        WorkbenchContext installed = new WorkbenchContext();
        WorkbenchSession.install(installed);
        assertSame(installed, WorkbenchSession.current());

        WorkbenchSession.setRepositorySession(session("A"));  // static facade routes to the installed context
        assertSame(installed.repositorySession(), WorkbenchSession.repositorySession());

        WorkbenchSession.reset();
        WorkbenchContext lazy = WorkbenchSession.current();    // a fresh default context appears on next use
        assertNotSame(installed, lazy);
        assertNull(lazy.repositorySession());
    }
}
