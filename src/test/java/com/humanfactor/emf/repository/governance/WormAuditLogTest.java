package com.humanfactor.emf.repository.governance;

import com.humanfactor.emf.repository.admin.audit.AuditEvent;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@link WormAuditLog} (production-readiness PROD-16): append-only + tamper-evident hash chain, a
 * retention floor before purge, and legal hold overriding retention.
 */
class WormAuditLogTest {

    private AuditEvent evt(String action, String target, long ts) {
        return new AuditEvent("admin", ts, action, target, "");
    }

    @Test
    void chainVerifiesForanUntamperedLog() {
        WormAuditLog log = new WormAuditLog(0);
        log.record(evt("a", "t1", 1));
        log.record(evt("b", "t2", 2));
        log.record(evt("c", "t3", 3));
        assertTrue(log.verifyIntegrity());
        assertEquals(3, log.events().size());
    }

    @Test
    void tamperingBreaksTheChain() {
        WormAuditLog log = new WormAuditLog(0);
        log.record(evt("a", "t1", 1));
        log.record(evt("b", "t2", 2));
        List<WormAuditLog.Sealed> genuine = log.sealed();
        assertTrue(WormAuditLog.verifyChain(genuine)); // the real chain verifies

        // Tamper: alter an event's action but keep its (now-wrong) chain hash → detected.
        WormAuditLog.Sealed original = genuine.get(0);
        List<WormAuditLog.Sealed> tampered = List.of(
                new WormAuditLog.Sealed(evt("FORGED", "t1", 1), original.sequence(), original.chainHash()),
                genuine.get(1));
        assertFalse(WormAuditLog.verifyChain(tampered), "an altered record must break the chain");

        // Deleting an interior record (reindexing) also breaks it.
        assertFalse(WormAuditLog.verifyChain(List.of(genuine.get(1))), "a removed record breaks the chain");
    }

    @Test
    void retentionFloorKeepsRecentRecords() {
        WormAuditLog log = new WormAuditLog(1000); // keep for 1000ms
        log.record(evt("old", "t1", 0));      // at t=0
        log.record(evt("recent", "t2", 900)); // at t=900

        int purged = log.purgeExpired(1500); // now=1500: old (age 1500) expired, recent (age 600) kept
        assertEquals(1, purged);
        assertEquals(List.of("recent"), log.events().stream().map(AuditEvent::action).toList());
        assertTrue(log.verifyIntegrity(), "the chain is re-sealed and still valid after a compliant purge");
    }

    @Test
    void legalHoldOverridesRetention() {
        LegalHoldRegistry holds = new LegalHoldRegistry();
        WormAuditLog log = new WormAuditLog(1000, holds, AuditEvent::target);
        log.record(evt("x", "tenant:acme", 0)); // expired by now=2000
        holds.place("tenant:acme");             // ...but held

        int purged = log.purgeExpired(2000);
        assertEquals(0, purged, "a held record is never purged, even past retention");
        assertEquals(1, log.events().size());
    }
}
