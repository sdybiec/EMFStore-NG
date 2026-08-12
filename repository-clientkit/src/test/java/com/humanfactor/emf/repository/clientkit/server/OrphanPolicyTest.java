package com.humanfactor.emf.repository.clientkit.server;

import java.net.URI;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OrphanPolicyTest {

    private static LocalServerRecord record(boolean persistent) {
        return new LocalServerRecord(1234, 1, 2, URI.create("http://localhost:1"), "tok", 0, persistent);
    }

    @Test
    void deadPidIsStaleRegardlessOfPersistence() {
        assertEquals(OrphanPolicy.Action.STALE, OrphanPolicy.decide(record(false), false, false));
        assertEquals(OrphanPolicy.Action.STALE, OrphanPolicy.decide(record(false), false, true));
        assertEquals(OrphanPolicy.Action.STALE, OrphanPolicy.decide(record(true), false, true));
    }

    @Test
    void aliveButUnconfirmedIsStale() {
        // a recycled pid: the process is alive but is not our server — never kill it
        assertEquals(OrphanPolicy.Action.STALE, OrphanPolicy.decide(record(false), true, false));
        assertEquals(OrphanPolicy.Action.STALE, OrphanPolicy.decide(record(true), true, false));
    }

    @Test
    void confirmedEphemeralIsReaped() {
        assertEquals(OrphanPolicy.Action.REAP, OrphanPolicy.decide(record(false), true, true));
    }

    @Test
    void confirmedPersistentIsAdopted() {
        assertEquals(OrphanPolicy.Action.ADOPT, OrphanPolicy.decide(record(true), true, true));
    }
}
