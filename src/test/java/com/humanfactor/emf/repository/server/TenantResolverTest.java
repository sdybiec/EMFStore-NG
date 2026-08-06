package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.resolver.MapTenantResolver;
import com.humanfactor.emf.repository.server.resolver.SingleTenantResolver;
import com.humanfactor.emf.repository.server.resolver.TenantResolver;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The tenant-membership resolvers (spec §13.2): identity → tenant, with sensible defaults. */
class TenantResolverTest {

    @Test
    void singleTenantPlacesEveryoneTogether() {
        TenantResolver r = new SingleTenantResolver("acme");
        assertEquals("acme", r.tenantOf("alice"));
        assertEquals("acme", r.tenantOf("bob"));
        assertEquals(SingleTenantResolver.DEFAULT_TENANT, new SingleTenantResolver().tenantOf("anyone"));
    }

    @Test
    void mapResolverUsesMembershipThenFallback() {
        TenantResolver r = new MapTenantResolver(Map.of("alice", "acme", "bob", "acme", "carol", "globex"), "guest");
        assertEquals("acme", r.tenantOf("alice"));
        assertEquals("globex", r.tenantOf("carol"));
        assertEquals("guest", r.tenantOf("stranger")); // unlisted → fallback
    }

    @Test
    void mapResolverRejectsANullFallback() {
        assertThrows(IllegalArgumentException.class, () -> new MapTenantResolver(Map.of(), null));
    }
}
