package com.humanfactor.emf.repository.api.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** The {@link AuditEvent} trace-id field, its no-trace convenience constructor, and {@link AuditEvent#withTraceId}. */
class AuditEventTest {

    @Test
    void theFiveArgConstructorLeavesNoTraceId() {
        AuditEvent event = new AuditEvent("alice", 1000, "acl-grant", "lib", "carol=WRITER");
        assertNull(event.traceId(), "a background/legacy record carries no trace id");
    }

    @Test
    void withTraceIdStampsACopy() {
        AuditEvent base = new AuditEvent("alice", 1000, "acl-grant", "lib", "carol=WRITER");
        AuditEvent stamped = base.withTraceId("abc123def456abc123def456abc12300");

        assertEquals("abc123def456abc123def456abc12300", stamped.traceId());
        assertEquals(base.actor(), stamped.actor());
        assertEquals(base.action(), stamped.action());
        assertEquals(base.target(), stamped.target());
        assertEquals(base.detail(), stamped.detail());
        assertEquals(base.timestamp(), stamped.timestamp());
        assertNull(base.traceId(), "the original is unchanged");
    }
}
