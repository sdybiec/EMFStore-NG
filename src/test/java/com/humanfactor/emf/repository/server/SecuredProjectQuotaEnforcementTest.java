package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.quota.InMemoryProjectQuota;
import com.humanfactor.emf.repository.server.quota.ProjectQuotaExceededException;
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
 * Per-project quota enforced in the secured commit path (spec §13.2, §14.7): each project draws
 * down its own budget, independent of every other project and of who writes. A commit that fits the
 * caller's identity budget can still be rejected because the project's history cap is reached, a
 * rejected commit refunds, and different projects never share a budget.
 */
class SecuredProjectQuotaEnforcementTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "edit");

    private SessionManager sessions;
    private SecuredRepositoryService secured;
    private InMemoryProjectQuota projectQuota;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        projectQuota = InMemoryProjectQuota.ofMaxOperations(3); // each project caps at 3 operations
        secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy())
                .withProjectQuota(projectQuota);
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
    void aProjectIsCappedIndependentlyOfOtherProjects() {
        SessionId sid = login();
        Version alphaBase = secured.share(sid, "alpha", bookProject(), log);
        Version betaBase = secured.share(sid, "beta", bookProject(), log);

        Version alpha1 = secured.commit(sid, "alpha", Branch.DEFAULT, alphaBase.id(), ops(2), log); // alpha: 2/3
        // alpha has 1 op left; a 2-op commit to alpha is rejected...
        assertThrows(ProjectQuotaExceededException.class,
                () -> secured.commit(sid, "alpha", Branch.DEFAULT, alpha1.id(), ops(2), log));

        // ...but beta has its own full budget.
        secured.commit(sid, "beta", Branch.DEFAULT, betaBase.id(), ops(3), log);

        assertEquals(new QuotaUsage(1, 2), secured.projectQuotaUsage("alpha"));
        assertEquals(new QuotaUsage(1, 3), secured.projectQuotaUsage("beta"));
    }

    @Test
    void aRejectedCommitConsumesNoProjectQuota() {
        SessionId sid = login();
        Version base = secured.share(sid, "alpha", bookProject(), log);
        Version v1 = secured.commit(sid, "alpha", Branch.DEFAULT, base.id(), ops(1), log); // advances head

        // Stale-base commit rejected by optimistic concurrency — its project reservation must refund.
        assertThrows(CommitRejectedException.class,
                () -> secured.commit(sid, "alpha", Branch.DEFAULT, base.id(), ops(1), log));

        assertEquals(new QuotaUsage(1, 1), secured.projectQuotaUsage("alpha"));
        // The refunded capacity is usable: two more ops still fit within the cap of 3.
        secured.commit(sid, "alpha", Branch.DEFAULT, v1.id(), ops(2), log);
        assertEquals(new QuotaUsage(2, 3), secured.projectQuotaUsage("alpha"));
    }
}
