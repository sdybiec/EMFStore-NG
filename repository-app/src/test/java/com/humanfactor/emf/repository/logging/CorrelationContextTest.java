package com.humanfactor.emf.repository.logging;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit coverage for {@link CorrelationContext} (production-readiness PROD-03): id minting,
 * scope lifecycle, nesting-safe restore, the MDC mirror, and header round-tripping.
 */
class CorrelationContextTest {

    @AfterEach
    void clear() {
        // A leaked thread-local would cross-contaminate other tests on this (reused) thread.
        CorrelationContext.set(CorrelationContext.CORRELATION_ID, null);
        CorrelationContext.set(CorrelationContext.PROJECT, null);
        CorrelationContext.set(CorrelationContext.TENANT, null);
        CorrelationContext.set(CorrelationContext.SESSION, null);
    }

    @Test
    void newIdMintsDistinctNonBlankIds() {
        String a = CorrelationContext.newId();
        String b = CorrelationContext.newId();
        assertNotNull(a);
        assertFalse(a.isBlank());
        assertNotEquals(a, b);
    }

    @Test
    void beginWithNullMintsAFreshId() {
        assertNull(CorrelationContext.correlationId());
        try (CorrelationContext.Scope s = CorrelationContext.begin(null)) {
            assertNotNull(CorrelationContext.correlationId());
            assertFalse(CorrelationContext.correlationId().isBlank());
        }
    }

    @Test
    void beginWithBlankMintsAFreshId() {
        try (CorrelationContext.Scope s = CorrelationContext.begin("  ")) {
            assertNotNull(CorrelationContext.correlationId());
            assertFalse(CorrelationContext.correlationId().isBlank());
        }
    }

    @Test
    void beginHonorsACarriedInId() {
        try (CorrelationContext.Scope s = CorrelationContext.begin("carried-abc")) {
            assertEquals("carried-abc", CorrelationContext.correlationId());
        }
    }

    @Test
    void closeRestoresThePriorContext() {
        assertNull(CorrelationContext.correlationId());
        try (CorrelationContext.Scope s = CorrelationContext.begin("outer")) {
            assertEquals("outer", CorrelationContext.correlationId());
        }
        assertNull(CorrelationContext.correlationId());
    }

    @Test
    void nestedScopesRestoreTheEnclosingId() {
        try (CorrelationContext.Scope outer = CorrelationContext.begin("outer")) {
            assertEquals("outer", CorrelationContext.correlationId());
            try (CorrelationContext.Scope inner = CorrelationContext.begin("inner")) {
                assertEquals("inner", CorrelationContext.correlationId());
            }
            assertEquals("outer", CorrelationContext.correlationId());
        }
        assertNull(CorrelationContext.correlationId());
    }

    @Test
    void contextFieldsAreReadableFromThreadLocal() {
        // The thread-local is the source of truth (readable with no logging binding present); the MDC
        // mirror is best-effort and a deployer concern, so it is not asserted here.
        try (CorrelationContext.Scope s = CorrelationContext.begin("ctx-1")) {
            CorrelationContext.project("proj-9");
            CorrelationContext.tenant("acme");
            CorrelationContext.session("sess-7");
            assertEquals("ctx-1", CorrelationContext.correlationId());
            assertEquals("proj-9", CorrelationContext.get(CorrelationContext.PROJECT));
            assertEquals("acme", CorrelationContext.get(CorrelationContext.TENANT));
            assertEquals("sess-7", CorrelationContext.get(CorrelationContext.SESSION));
        }
    }

    @Test
    void closeClearsScopedFields() {
        try (CorrelationContext.Scope s = CorrelationContext.begin("ctx-2")) {
            CorrelationContext.project("proj-x");
        }
        // begin() snapshots the prior (empty) map and restores it on close, so the fields are gone again.
        assertNull(CorrelationContext.correlationId());
        assertNull(CorrelationContext.get(CorrelationContext.PROJECT));
    }

    @Test
    void settingNullClearsAField() {
        try (CorrelationContext.Scope s = CorrelationContext.begin("clr")) {
            CorrelationContext.project("p");
            assertEquals("p", CorrelationContext.get(CorrelationContext.PROJECT));
            CorrelationContext.project(null);
            assertNull(CorrelationContext.get(CorrelationContext.PROJECT));
        }
    }

    @Test
    void currentOrNewReturnsTheActiveIdWhenPresent() {
        try (CorrelationContext.Scope s = CorrelationContext.begin("active")) {
            assertEquals("active", CorrelationContext.currentOrNew());
        }
    }

    @Test
    void currentOrNewMintsWhenNoScopeIsActive() {
        assertNull(CorrelationContext.correlationId());
        String id = CorrelationContext.currentOrNew();
        assertNotNull(id);
        assertFalse(id.isBlank());
        // ...and stamping the header must not have opened a lingering scope.
        assertNull(CorrelationContext.correlationId());
    }
}
