package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.quota.BranchQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.InMemoryBranchQuota;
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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.humanfactor.emf.repository.api.CommitRejectedException;

/**
 * Per-branch quota enforced in the secured commit path (spec §13.2, §14.7): each branch of a project
 * draws down its own budget, so exhausting one branch's cap leaves a sibling branch's full budget
 * intact. A rejected commit refunds, and the branch cap is keyed to the (project, branch) pair.
 */
class SecuredBranchQuotaEnforcementTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "edit");

    private SessionManager sessions;
    private SecuredRepositoryService secured;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy())
                .withBranchQuota(InMemoryBranchQuota.ofMaxOperations(3)); // each branch caps at 3 ops
    }

    private SessionId login() {
        return sessions.login(new Credentials("alice", "pw")).id();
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
    void siblingBranchesAreCappedIndependently() {
        SessionId sid = login();
        Version v0 = secured.share(sid, "proj", bookProject(), log);
        secured.createBranch(sid, "proj", v0.id(), "feature"); // branch off the root

        Version trunk1 = secured.commit(sid, "proj", Branch.DEFAULT, v0.id(), ops(2), log); // trunk: 2/3
        // trunk has 1 op left → a 2-op commit to trunk is rejected...
        assertThrows(BranchQuotaExceededException.class,
                () -> secured.commit(sid, "proj", Branch.DEFAULT, trunk1.id(), ops(2), log));

        // ...but the feature branch has its own full budget.
        secured.commit(sid, "proj", "feature", v0.id(), ops(3), log);

        assertEquals(new QuotaUsage(1, 2), secured.branchQuotaUsage("proj", Branch.DEFAULT));
        assertEquals(new QuotaUsage(1, 3), secured.branchQuotaUsage("proj", "feature"));
    }

    @Test
    void aRejectedCommitConsumesNoBranchQuota() {
        SessionId sid = login();
        Version v0 = secured.share(sid, "proj", bookProject(), log);
        Version v1 = secured.commit(sid, "proj", Branch.DEFAULT, v0.id(), ops(1), log); // advances head

        // Stale-base commit rejected by optimistic concurrency — its branch reservation must refund.
        assertThrows(CommitRejectedException.class,
                () -> secured.commit(sid, "proj", Branch.DEFAULT, v0.id(), ops(1), log));

        assertEquals(new QuotaUsage(1, 1), secured.branchQuotaUsage("proj", Branch.DEFAULT));
        secured.commit(sid, "proj", Branch.DEFAULT, v1.id(), ops(2), log); // refunded capacity is usable
        assertEquals(new QuotaUsage(2, 3), secured.branchQuotaUsage("proj", Branch.DEFAULT));
    }
}
