package com.humanfactor.emf.repository.clientkit.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;

/** Headless coverage of the M10 §5 trace correlation. */
class TraceCorrelationTest {

    private static TraceEntry versioned(String from, String to) {
        return new TraceEntry(3, 1000, 20, "commit", "P", "abc123def456abc123def456abc12300",
                "COMMITTED", false, null, from, to);
    }

    @Test
    void aVersionedCommitRowExposesItsChangePackageRange() {
        TraceCorrelation c = new TraceCorrelation(versioned("v1", "v2"));
        assertTrue(c.hasChangePackage());
        assertEquals("P", c.projectId());
        assertEquals(new VersionId("v1"), c.from());
        assertEquals(new VersionId("v2"), c.to());
        assertEquals("abc123def456abc123def456abc12300", c.traceId());
    }

    @Test
    void aRowWithoutAVersionRangeHasNoChangePackage() {
        TraceEntry login = new TraceEntry(0, 1, 1, "login", null,
                "abc123def456abc123def456abc12300", "OK", false, null, null, null);
        TraceCorrelation c = new TraceCorrelation(login);
        assertFalse(c.hasChangePackage());
        assertNull(c.from());
        assertNull(c.to());
    }

    @Test
    void matchesAnAuditEventByExactTraceId() {
        TraceCorrelation c = new TraceCorrelation(versioned("v1", "v2"));
        String trace = "abc123def456abc123def456abc12300";
        AuditEvent sameTrace = new AuditEvent("alice", 1000, "acl-grant", "lib", "carol=WRITER", trace);
        AuditEvent otherTrace = new AuditEvent("alice", 1000, "acl-grant", "lib", "carol=WRITER",
                "ffffffffffffffffffffffffffffffff");

        assertTrue(c.matchesAudit(sameTrace), "same propagated trace id → exact match");
        assertFalse(c.matchesAudit(otherTrace), "a different trace id does not match, even on the same target");
    }

    @Test
    void exactTraceIdWinsOverTheVersionHeuristic() {
        // The event names the row's version (would match heuristically) but carries a different trace id — the
        // exact trace-id key takes precedence and rejects it.
        TraceCorrelation c = new TraceCorrelation(versioned("v1", "v2"));
        AuditEvent misleading = new AuditEvent("alice", 1000, "acl-grant", "lib @ v2", "landed v2",
                "ffffffffffffffffffffffffffffffff");
        assertFalse(c.matchesAudit(misleading));
    }

    @Test
    void matchesAnAuditEventThatNamesTheResultingVersion() {
        TraceCorrelation c = new TraceCorrelation(versioned("v1", "v2"));
        AuditEvent onVersion = new AuditEvent("alice", 1000, "commit", "project P @ v2", "committed 3 ops");
        AuditEvent detailOnly = new AuditEvent("alice", 1000, "commit", "project P", "landed v2");
        AuditEvent other = new AuditEvent("bob", 900, "commit", "project P @ v9", "committed 1 op");

        assertTrue(c.matchesAudit(onVersion), "version id in the target");
        assertTrue(c.matchesAudit(detailOnly), "version id in the detail");
        assertFalse(c.matchesAudit(other), "a different version does not match");
    }

    @Test
    void aNonVersionedRowMatchesNoAudit() {
        TraceEntry errored = new TraceEntry(1, 1, 1, "commit", "P",
                "abc123def456abc123def456abc12300", "ERROR", true, "boom", "v1", null);
        TraceCorrelation c = new TraceCorrelation(errored);
        assertFalse(c.hasChangePackage(), "no toVersion → no change package");
        assertFalse(c.matchesAudit(new AuditEvent("a", 1, "commit", "P @ v2", "x")));
    }
}
