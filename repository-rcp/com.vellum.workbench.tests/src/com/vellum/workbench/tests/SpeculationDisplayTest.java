package com.vellum.workbench.tests;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.vellum.workbench.ui.WorkbenchBootstrap;
import com.vellum.workbench.ui.WorkbenchBootstrap.Capability;
import com.vellum.workbench.ui.services.SpeculationService;
import com.vellum.workbench.ui.session.WorkbenchContext;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * The workbench side of the speculative display (offline-client spec §10.6; ADR 0006 phase 5): the
 * {@link SpeculationService} adapter is constructor-injected like its three siblings, an unconnected workbench shows
 * nothing rather than throwing, and the capability is separable from presence.
 *
 * <h2>What this covers and what covers the rest</h2>
 * The decoration's <em>text</em> is composed by {@code SpeculativeView.summary}, which
 * {@code SpeculativeViewTest} pins, and the orchestration behind it by {@code SpeculationManagerHeadlessTest} —
 * both headless, both over real operations. What is left for here is the part only the workbench has: that the
 * adapter survives a workbench with no session (which is how every workbench starts), that it never reaches a
 * process-wide static to find one, and that a host can enable presence without enabling this.
 *
 * <p>The label provider's own concatenation is <b>not</b> directly asserted anywhere, and that is a named gap rather
 * than an oversight: {@code WorkspaceLabelProvider.getText} reads three service singletons, so proving one row's
 * text would mean injecting one of the three and leaving the others reaching statics — a worse shape than the gap.
 * It is reached, though: the live SWTBot tests in this bundle build real project and element rows through that
 * provider, so a decoration that threw would redden them.
 */
public final class SpeculationDisplayTest {

    @Test
    public void theServiceIsConstructorInjectedAndRejectsANullContext() {
        assertThrows(NullPointerException.class, () -> new SpeculationService(null));
    }

    /**
     * An unconnected workbench shows nothing and throws nothing — the quiet default, and the state every workbench
     * is in while it starts up.
     *
     * <p>{@code summaryFor} returns {@code null} rather than {@code ""} on purpose: a caller appends it only when it
     * is non-null, so an undecorated row is not silently widened by an empty suffix.
     */
    @Test
    public void anUnconnectedServiceShowsNothingAndThrowsNothing() {
        SpeculationService service = new SpeculationService(new WorkbenchContext());
        service.start(); // registers on the injected context; no session there → no channels
        try {
            assertEquals("no peers without a connection", 0, service.speculatingIn("proj").size());
            assertEquals("and no summaries", 0, service.summariesIn("proj").size());
            assertNull("an undecorated row gets null, not an empty suffix",
                    service.summaryFor("proj", ModelElementId.fromString("some-element")));
            assertFalse("nothing to collide with", service.collidesIn("proj"));
            assertTrue("and a view for an unknown peer is inert", service.viewOf("proj", "ana").isEmpty());
        } finally {
            service.shutdown();
        }
    }

    /** Start and shutdown are idempotent, because the bootstrap may run either more than once. */
    @Test
    public void startAndShutdownAreIdempotent() {
        SpeculationService service = new SpeculationService(new WorkbenchContext());
        service.start();
        service.start();
        service.shutdown();
        service.shutdown();
        assertEquals(0, service.speculatingIn("proj").size());
    }

    /**
     * A host can enable presence without enabling speculation.
     *
     * <p>The claim the separate endpoint, the separate server flag and the separate preference all exist to support,
     * pinned at the one place a host actually chooses: "show me who else is here" must not imply "fan out everyone's
     * uncommitted work".
     */
    @Test
    public void presenceCanBeEnabledWithoutSpeculation() {
        WorkbenchBootstrap presenceOnly = WorkbenchBootstrap.of(Capability.WORKSPACE, Capability.PRESENCE);

        assertTrue("presence is on", presenceOnly.has(Capability.PRESENCE));
        assertFalse("and speculation is not, which is the whole point of two capabilities",
                presenceOnly.has(Capability.SPECULATION));
    }

    /** And the full workbench profile carries it, so the feature is reachable in the product. */
    @Test
    public void theFullProfileCarriesSpeculation() {
        assertTrue(WorkbenchBootstrap.full().has(Capability.SPECULATION));
    }
}
