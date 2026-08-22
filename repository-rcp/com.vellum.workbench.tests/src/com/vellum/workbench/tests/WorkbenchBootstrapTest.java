package com.vellum.workbench.tests;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.vellum.workbench.ui.WorkbenchBootstrap;
import com.vellum.workbench.ui.WorkbenchBootstrap.Capability;
import org.junit.Test;

/**
 * Unit coverage for {@link WorkbenchBootstrap}'s capability composition — the contract that lets the full Vellum
 * Workbench and the minimal shell share one start/stop code path while enabling different capability sets. Only the
 * pure {@code of}/{@code full}/{@code has} logic is exercised; {@code start()}/{@code stop()} touch running-workbench
 * singletons and are covered by the live smoke test instead.
 */
public final class WorkbenchBootstrapTest {

    @Test
    public void fullEnablesEveryCapability() {
        WorkbenchBootstrap full = WorkbenchBootstrap.full();
        for (Capability capability : Capability.values()) {
            assertTrue("full() enables " + capability, full.has(capability));
        }
    }

    @Test
    public void ofEnablesOnlyTheGivenCapabilities() {
        WorkbenchBootstrap workspaceOnly = WorkbenchBootstrap.of(Capability.WORKSPACE);
        assertTrue("the minimal shell's WORKSPACE profile", workspaceOnly.has(Capability.WORKSPACE));
        assertFalse("no auto-update in the minimal profile", workspaceOnly.has(Capability.AUTO_UPDATE));
        assertFalse("no sync engine in the minimal profile", workspaceOnly.has(Capability.SYNC_ENGINE));
        assertFalse("no presence in the minimal profile", workspaceOnly.has(Capability.PRESENCE));
        assertFalse("no join-diagnostics in the minimal profile", workspaceOnly.has(Capability.JOIN_DIAGNOSTICS));
    }

    @Test
    public void ofWithNoCapabilitiesEnablesNothing() {
        WorkbenchBootstrap none = WorkbenchBootstrap.of();
        for (Capability capability : Capability.values()) {
            assertFalse("of() with no args enables nothing: " + capability, none.has(capability));
        }
    }
}
