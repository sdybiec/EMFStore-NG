package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.resolver.MapTenantResolver;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.quota.InMemoryIdentityQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryTenantQuota;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import com.humanfactor.emf.repository.server.quota.TenantQuotaExceededException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Tenant-level quota enforced in the secured commit path (spec §13.2, §14.7): all identities in a
 * tenant draw down one aggregate budget, so a commit that fits the caller's own identity budget can
 * still be rejected because the tenant ceiling is exhausted by a <em>teammate</em>. A rejected
 * commit refunds the tenant budget, and both scopes are enforced together.
 */
class SecuredTenantQuotaEnforcementTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("system", Instant.EPOCH, "edit");

    private SessionManager sessions;
    private SecuredRepositoryService secured;
    private InMemoryTenantQuota tenantQuota;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
        sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        tenantQuota = InMemoryTenantQuota.ofMaxOperations(5); // whole tenant shares 5 operations
        // Both users belong to tenant "acme"; identity budgets are generous so the tenant cap bites.
        secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy())
                .withIdentityQuota(InMemoryIdentityQuota.ofMaxOperations(100))
                .withTenantQuota(tenantQuota, new MapTenantResolver(
                        Map.of("alice", "acme", "bob", "acme"), "acme"));
    }

    private SessionId login(String user) {
        return sessions.login(new Credentials(user, "pw")).id();
    }

    private ChangePackage ops(int count) {
        List<AbstractOperation> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(new AttributeOperation(book, "title", null, "v" + i));
        }
        return new ChangePackage(list, log);
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    @Test
    void teammatesShareOneTenantBudget() {
        SessionId alice = login("alice");
        Version base = secured.share(alice, "proj", bookProject(), log);
        secured.grantAccess(alice, "proj", "bob", Role.WRITER); // bob may write too

        Version v1 = secured.commit(alice, "proj", Branch.DEFAULT, base.id(), ops(3), log); // tenant: 3/5
        SessionId bob = login("bob");
        // Bob's own identity budget is 100, but only 2 of the tenant's 5 ops remain.
        assertThrows(TenantQuotaExceededException.class,
                () -> secured.commit(bob, "proj", Branch.DEFAULT, v1.id(), ops(3), log));

        // The rejected commit refunded the tenant budget; a 2-op commit from bob still fits (3+2=5).
        secured.commit(bob, "proj", Branch.DEFAULT, v1.id(), ops(2), log);
        assertEquals(new QuotaUsage(2, 5), tenantQuota.usage("acme"));
    }

    @Test
    void tenantUsageIsReadableForTheCaller() {
        SessionId alice = login("alice");
        Version base = secured.share(alice, "proj", bookProject(), log);
        secured.commit(alice, "proj", Branch.DEFAULT, base.id(), ops(2), log);

        assertEquals(new QuotaUsage(1, 2), secured.tenantQuotaUsage(alice));
    }
}
