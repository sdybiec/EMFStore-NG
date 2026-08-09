package com.humanfactor.emf.repository.admin.audit;

import com.humanfactor.emf.repository.crypto.KeyUsageEvent;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.humanfactor.emf.repository.api.admin.AuditEvent;

/**
 * Verifies {@link SecurityEventShipper} forwards only the security signals a SIEM cares about
 * (production-readiness PROD-08): denied key-opens and auth failures become {@link AuditEvent}s on the sink;
 * a successful key use is not shipped as a security event.
 */
class SecurityEventShipperTest {

    private final List<AuditEvent> shipped = new ArrayList<>();
    private final AuditSink sink = shipped::add;

    @Test
    void shipsaDeniedKeyOpen() {
        SecurityEventShipper shipper = new SecurityEventShipper(sink, () -> 1000L);
        shipper.onKeyUsage(new KeyUsageEvent("acme", "open", "denied", 5000L, "revoked generation"));

        assertEquals(1, shipped.size());
        AuditEvent e = shipped.get(0);
        assertEquals(SecurityEventShipper.KEY_OPEN_DENIED, e.action());
        assertEquals("tenant:acme", e.target());
        assertEquals(5000L, e.timestamp()); // carries the event's own timestamp
        assertTrue(e.detail().contains("revoked generation"));
    }

    @Test
    void ignoresaSuccessfulKeyUse() {
        SecurityEventShipper shipper = new SecurityEventShipper(sink, () -> 1000L);
        shipper.onKeyUsage(new KeyUsageEvent("acme", "open", "ok", 5000L, "512 bytes"));
        assertTrue(shipped.isEmpty());
    }

    @Test
    void shipsanAuthFailure() {
        SecurityEventShipper shipper = new SecurityEventShipper(sink, () -> 1700L);
        shipper.onAuthFailure("mallory", "bad password");

        assertEquals(1, shipped.size());
        AuditEvent e = shipped.get(0);
        assertEquals(SecurityEventShipper.AUTH_FAILURE, e.action());
        assertEquals("mallory", e.actor());
        assertEquals(1700L, e.timestamp());
    }

    @Test
    void anUnknownActorIsLabelledNotNull() {
        SecurityEventShipper shipper = new SecurityEventShipper(sink, () -> 1L);
        shipper.onAuthFailure(null, "no such user");
        assertEquals("unknown", shipped.get(0).actor());
    }
}
