package com.vellum.workbench.tests;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

/**
 * {@link KnownGap} inverts a verdict, so it is the one helper whose own failure would turn every gap it wraps into a
 * pass. Both directions are pinned here, without a workbench: a failing assertion is an open gap, and a passing one
 * is a closed gap that must be reported.
 */
public final class KnownGapTest {

    @Test
    public void aFailingAssertionIsAnOpenGapAndPasses() {
        KnownGap.stillOpen("a gap", "nothing yet", () -> {
            throw new AssertionError("not yet");
        });
    }

    @Test
    public void aPassingAssertionIsAClosedGapAndFailsNamingTheWork() {
        try {
            KnownGap.stillOpen("a gap", "the work that closed it", () -> { });
        } catch (AssertionError closed) {
            assertTrue("the failure must name the gap and the work: " + closed.getMessage(),
                    closed.getMessage().contains("a gap") && closed.getMessage().contains("the work that closed it"));
            return;
        }
        fail("a closed gap passed silently");
    }

    @Test
    public void anErrorThatIsNotAnAssertionIsNotAnOpenGap() {
        try {
            KnownGap.stillOpen("a gap", "nothing yet", () -> {
                throw new IllegalStateException("the setup broke");
            });
        } catch (IllegalStateException broken) {
            return; // propagated: a broken setup is not mistaken for an open gap
        }
        fail("an exception that is not an assertion failure was swallowed as an open gap");
    }
}
