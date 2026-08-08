package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.quota.IdentityQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.InMemoryIdentityQuota;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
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
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.humanfactor.emf.repository.api.CommitRejectedException;

/**
 * Identity-keyed quota enforced in the secured commit path (spec §13.2, §14.7): every commit is
 * charged to the authenticated caller's cumulative budget. A commit that would exceed it is
 * rejected, and — crucially — a commit rejected for an unrelated reason (a stale base) consumes no
 * quota, because the reservation is cancelled rather than confirmed.
 */
class SecuredIdentityQuotaEnforcementTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "edit");

    private SessionManager sessions;
    private SecuredRepositoryService secured;
    private InMemoryIdentityQuota quota;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        quota = InMemoryIdentityQuota.ofMaxOperations(3);
        secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy())
                .withIdentityQuota(quota);
    }

    private SessionId login() {
        return sessions.login(new Credentials("alice", "pw")).id();
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage ops(int count) {
        List<AbstractOperation> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(new AttributeOperation(book, "title", null, "v" + i));
        }
        return new ChangePackage(list, log);
    }

    @Test
    void commitsWithinBudgetSucceedAndAccrue() {
        SessionId sid = login();
        Version base = secured.share(sid, "proj", bookProject(), log);

        Version v = secured.commit(sid, "proj", Branch.DEFAULT, base.id(), ops(2), log);

        assertEquals(new QuotaUsage(1, 2), quota.usage("alice"));
        assertEquals(v.id(), secured.headOf(sid, "proj", Branch.DEFAULT));
    }

    @Test
    void aCommitThatExceedsTheBudgetIsRejected() {
        SessionId sid = login();
        Version base = secured.share(sid, "proj", bookProject(), log);
        Version v1 = secured.commit(sid, "proj", Branch.DEFAULT, base.id(), ops(2), log); // uses 2 of 3

        // The next commit needs 2 more ops but only 1 remains → rejected before it is applied.
        assertThrows(IdentityQuotaExceededException.class,
                () -> secured.commit(sid, "proj", Branch.DEFAULT, v1.id(), ops(2), log));

        // Budget unchanged, head unchanged — the over-quota commit did not land.
        assertEquals(new QuotaUsage(1, 2), quota.usage("alice"));
        assertEquals(v1.id(), secured.headOf(sid, "proj", Branch.DEFAULT));

        // A commit that fits still goes through.
        secured.commit(sid, "proj", Branch.DEFAULT, v1.id(), ops(1), log);
        assertEquals(new QuotaUsage(2, 3), quota.usage("alice"));
    }

    @Test
    void aRejectedCommitConsumesNoQuota() {
        SessionId sid = login();
        Version base = secured.share(sid, "proj", bookProject(), log);
        Version v1 = secured.commit(sid, "proj", Branch.DEFAULT, base.id(), ops(1), log); // advances head

        // A stale-base commit is rejected by optimistic concurrency — its reservation must refund.
        assertThrows(CommitRejectedException.class,
                () -> secured.commit(sid, "proj", Branch.DEFAULT, base.id(), ops(1), log));

        assertEquals(new QuotaUsage(1, 1), quota.usage("alice"), "a rejected commit costs no quota");

        // The refunded capacity is usable: two more ops still fit within the budget of 3.
        secured.commit(sid, "proj", Branch.DEFAULT, v1.id(), ops(2), log);
        assertEquals(new QuotaUsage(2, 3), quota.usage("alice"));
    }
}
