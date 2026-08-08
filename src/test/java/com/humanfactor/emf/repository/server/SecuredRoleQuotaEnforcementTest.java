package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.resolver.AclRoleResolver;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.quota.InMemoryRoleQuota;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import com.humanfactor.emf.repository.server.quota.RoleQuotaExceededException;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.humanfactor.emf.repository.api.CommitRejectedException;

/**
 * Per-role quota enforced in the secured commit path (spec §10, §13.2, §14.7): a commit is charged
 * to the role the writer acts in, so everyone sharing a role draws down one budget — two writers
 * pool the {@code WRITER} allowance — while a different role (an admin) has its own. A rejected
 * commit refunds the role budget.
 */
class SecuredRoleQuotaEnforcementTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("system", Instant.EPOCH, "edit");

    private SessionManager sessions;
    private AclAuthorizationStrategy acl;
    private SecuredRepositoryService secured;
    private InMemoryRoleQuota roleQuota;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw").addUser("carol", "pw");
        sessions = new SessionManager(users);
        acl = new AclAuthorizationStrategy();
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        roleQuota = InMemoryRoleQuota.ofMaxOperations(3); // each role shares a 3-operation allowance
        secured = new SecuredRepositoryService(rs, sessions, acl)
                .withRoleQuota(roleQuota, new AclRoleResolver(acl));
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
    void writersPoolOneRoleBudgetWhileAdminHasItsOwn() {
        SessionId alice = login("alice");
        Version v0 = secured.share(alice, "proj", bookProject(), log); // alice becomes ADMIN
        secured.grantAccess(alice, "proj", "bob", Role.WRITER);
        secured.grantAccess(alice, "proj", "carol", Role.WRITER);

        // Bob (WRITER) uses 2 of the WRITER role's 3 ops.
        Version v1 = secured.commit(login("bob"), "proj", Branch.DEFAULT, v0.id(), ops(2), log);
        // Carol is also a WRITER, so only 1 op remains in the shared WRITER budget → her 2-op commit fails.
        assertThrows(RoleQuotaExceededException.class,
                () -> secured.commit(login("carol"), "proj", Branch.DEFAULT, v1.id(), ops(2), log));

        // Alice acts in the ADMIN role — a separate budget, unaffected by the writers.
        Version v2 = secured.commit(alice, "proj", Branch.DEFAULT, v1.id(), ops(3), log);

        assertEquals(new QuotaUsage(1, 2), secured.roleQuotaUsage("WRITER"));
        assertEquals(new QuotaUsage(1, 3), secured.roleQuotaUsage("ADMIN"));
        assertEquals(v2.id(), secured.headOf(alice, "proj", Branch.DEFAULT));
    }

    @Test
    void aRejectedCommitConsumesNoRoleQuota() {
        SessionId alice = login("alice");
        Version v0 = secured.share(alice, "proj", bookProject(), log);
        Version v1 = secured.commit(alice, "proj", Branch.DEFAULT, v0.id(), ops(1), log); // ADMIN: 1

        // Stale-base commit rejected — its role reservation must refund.
        assertThrows(CommitRejectedException.class,
                () -> secured.commit(alice, "proj", Branch.DEFAULT, v0.id(), ops(1), log));

        assertEquals(new QuotaUsage(1, 1), secured.roleQuotaUsage("ADMIN"));
        secured.commit(alice, "proj", Branch.DEFAULT, v1.id(), ops(2), log); // refunded capacity usable
        assertEquals(new QuotaUsage(2, 3), secured.roleQuotaUsage("ADMIN"));
    }
}
