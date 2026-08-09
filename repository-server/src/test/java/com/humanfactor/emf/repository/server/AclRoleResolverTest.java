package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.resolver.AclRoleResolver;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Role;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The ACL-backed role resolver (spec §10, §13.2): reads the caller's per-project role name. */
class AclRoleResolverTest {

    @Test
    void resolvesTheGrantedRoleNamePerProject() {
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();
        acl.grant("proj", "alice", Role.ADMIN);
        acl.grant("proj", "bob", Role.WRITER);

        AclRoleResolver resolver = new AclRoleResolver(acl);
        assertEquals("ADMIN", resolver.roleOf("alice", "proj"));
        assertEquals("WRITER", resolver.roleOf("bob", "proj"));
    }

    @Test
    void anIdentityWithNoGrantResolvesToTheSentinel() {
        AclRoleResolver resolver = new AclRoleResolver(new AclAuthorizationStrategy());
        assertEquals(AclRoleResolver.NO_ROLE, resolver.roleOf("stranger", "proj"));
        assertEquals("guest", new AclRoleResolver(new AclAuthorizationStrategy(), "guest")
                .roleOf("stranger", "proj"));
    }
}
