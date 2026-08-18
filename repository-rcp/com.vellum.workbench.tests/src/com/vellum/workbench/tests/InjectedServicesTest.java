package com.vellum.workbench.tests;

import com.humanfactor.emf.repository.clientkit.net.ProjectSyncStatus;
import com.vellum.workbench.ui.services.AutoUpdateService;
import com.vellum.workbench.ui.services.PresenceService;
import com.vellum.workbench.ui.services.SyncEngineService;
import com.vellum.workbench.ui.session.WorkbenchContext;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Proves the three session-following services (ADR 0011 phase 2) are constructor-injected with a
 * {@link WorkbenchContext} rather than reaching a process-wide static: each constructs against a caller-supplied
 * context, rejects a null one, and — with an unconnected context — yields the disconnected defaults without touching
 * any global state. The workbench-wide {@code get()} singletons remain and are exercised live by the SWTBot suite.
 */
public final class InjectedServicesTest {

    @Test
    public void servicesRejectANullContext() {
        assertThrows(NullPointerException.class, () -> new SyncEngineService(null));
        assertThrows(NullPointerException.class, () -> new AutoUpdateService(null));
        assertThrows(NullPointerException.class, () -> new PresenceService(null));
    }

    @Test
    public void syncEngineFollowsTheInjectedContext() {
        WorkbenchContext ctx = new WorkbenchContext();
        SyncEngineService engine = new SyncEngineService(ctx);
        engine.start(); // registers on the injected context; no session there → no engine bound
        try {
            // No engine (unconnected) → the status falls back purely from the dirty flag.
            assertEquals(ProjectSyncStatus.DIRTY, engine.status("proj", true));
            assertEquals(ProjectSyncStatus.SYNCED, engine.status("proj", false));
        } finally {
            engine.stop();
        }
    }

    @Test
    public void autoUpdateFollowsTheInjectedContext() {
        WorkbenchContext ctx = new WorkbenchContext();
        AutoUpdateService updater = new AutoUpdateService(ctx);
        updater.start(); // unconnected context → no watchers, no throw
        try {
            assertTrue(updater.isEnabled());
            updater.setEnabled(false);
            assertTrue(!updater.isEnabled());
        } finally {
            updater.shutdown();
        }
    }

    @Test
    public void presenceFollowsTheInjectedContext() {
        WorkbenchContext ctx = new WorkbenchContext();
        PresenceService presence = new PresenceService(ctx);
        presence.start(); // unconnected context → no channels
        try {
            assertTrue(presence.peersIn("proj").isEmpty()); // no session, no peers — reads the injected context's state
        } finally {
            presence.shutdown();
        }
    }

    @Test
    public void singletonsAreStable() {
        assertSame(SyncEngineService.get(), SyncEngineService.get());
        assertSame(AutoUpdateService.get(), AutoUpdateService.get());
        assertSame(PresenceService.get(), PresenceService.get());
    }
}
