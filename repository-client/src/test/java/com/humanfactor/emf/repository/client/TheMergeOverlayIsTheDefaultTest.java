package com.humanfactor.emf.repository.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The client's merge runs on the overlay unless told otherwise (design note {@code metamodel-aware-merging.md}, step 2).
 * Pinned here because nothing else would notice: both paths pass every behavioural suite, which is what made the
 * overlay safe to make the default, and is also why a default quietly reverted would go unseen.
 */
class TheMergeOverlayIsTheDefaultTest {

    @Test
    void mergesRunOnTheOverlayUnlessTheSwitchSaysFalse() {
        String was = System.getProperty("vellum.mergeOverlay");
        try {
            System.clearProperty("vellum.mergeOverlay");
            assertTrue(SynchronizationController.mergesOnAnOverlay(), "unset: the overlay");
            System.setProperty("vellum.mergeOverlay", "true");
            assertTrue(SynchronizationController.mergesOnAnOverlay(), "true: the overlay");
            System.setProperty("vellum.mergeOverlay", "FALSE");
            assertFalse(SynchronizationController.mergesOnAnOverlay(), "false, in any case: in place");
        } finally {
            if (was == null) {
                System.clearProperty("vellum.mergeOverlay");
            } else {
                System.setProperty("vellum.mergeOverlay", was);
            }
        }
    }
}
