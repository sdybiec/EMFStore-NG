package com.humanfactor.emf.repository.clientkit.realtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.realtime.UpdateAdmission.Signals;
import org.junit.jupiter.api.Test;

/** The pure admission policies (offline-client spec §10.4): when each one lets an auto-update through. */
class AdmissionGuardsTest {

    private static Signals signals(boolean dirty, boolean composite, long idleMs) {
        return new Signals(dirty, composite, idleMs);
    }

    @Test
    void applyImmediatelyAlwaysAdmits() {
        UpdateAdmission policy = UpdateAdmission.applyImmediately();
        assertTrue(policy.admits(signals(true, true, 0)));
        assertTrue(policy.admits(signals(false, false, Long.MAX_VALUE)));
    }

    @Test
    void deferWhileDirtyAdmitsOnlyWhenCleanAndNoCompositeOpen() {
        DeferWhileDirtyGuard policy = new DeferWhileDirtyGuard();
        assertTrue(policy.admits(signals(false, false, 0)), "clean, no composite → apply");
        assertFalse(policy.admits(signals(true, false, 0)), "dirty → defer");
        assertFalse(policy.admits(signals(false, true, 0)), "composite open → defer");
        assertFalse(policy.admits(signals(true, true, 0)), "dirty and composite → defer");
    }

    @Test
    void idleOnlyAdmitsOnceIdleLongEnoughAndNoCompositeOpen() {
        IdleOnlyGuard policy = new IdleOnlyGuard(500);
        assertFalse(policy.admits(signals(false, false, 200)), "still typing → defer");
        assertTrue(policy.admits(signals(false, false, 500)), "idle exactly the threshold → apply");
        assertTrue(policy.admits(signals(true, false, 1_000)), "idle long enough → apply even with pending edits");
        assertFalse(policy.admits(signals(false, true, 1_000)), "composite open → defer even when idle");
    }

    @Test
    void idleOnlyRejectsNegativeThreshold() {
        assertThrows(IllegalArgumentException.class, () -> new IdleOnlyGuard(-1));
    }
}
