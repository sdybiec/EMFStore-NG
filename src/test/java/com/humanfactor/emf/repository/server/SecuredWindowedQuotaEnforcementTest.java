package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import com.humanfactor.emf.repository.server.quota.WindowedCommitQuota;
import com.humanfactor.emf.repository.server.quota.WindowedQuotaExceededException;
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
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.humanfactor.emf.repository.api.CommitRejectedException;

/**
 * Time-window quota enforced in the secured commit path (spec §13.2, §14.7): the repository accepts
 * a bounded volume of commits per window regardless of who writes, and the budget refreshes when the
 * window advances. A rejected commit consumes no window budget.
 */
class SecuredWindowedQuotaEnforcementTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "edit");

    private final AtomicLong clock = new AtomicLong(10_000);
    private SessionManager sessions;
    private SecuredRepositoryService secured;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        // 3 operations per 1000ms window, repository-wide.
        secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy())
                .withWindowedQuota(new WindowedCommitQuota(
                        WindowedCommitQuota.UNLIMITED, 3, 1_000, clock::get));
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
    void throughputIsCappedPerWindowAndRefreshes() {
        SessionId sid = login();
        Version v0 = secured.share(sid, "proj", bookProject(), log);

        Version v1 = secured.commit(sid, "proj", Branch.DEFAULT, v0.id(), ops(2), log); // window: 2/3
        // Only 1 op remains this window → a 2-op commit is rejected regardless of the ample per-subject room.
        assertThrows(WindowedQuotaExceededException.class,
                () -> secured.commit(sid, "proj", Branch.DEFAULT, v1.id(), ops(2), log));
        assertEquals(new QuotaUsage(1, 2), secured.windowQuotaUsage());

        clock.addAndGet(1_000); // next window
        assertEquals(new QuotaUsage(0, 0), secured.windowQuotaUsage());
        Version v2 = secured.commit(sid, "proj", Branch.DEFAULT, v1.id(), ops(3), log); // fresh budget
        assertEquals(v2.id(), secured.headOf(sid, "proj", Branch.DEFAULT));
        assertEquals(new QuotaUsage(1, 3), secured.windowQuotaUsage());
    }

    @Test
    void aRejectedCommitConsumesNoWindowQuota() {
        SessionId sid = login();
        Version v0 = secured.share(sid, "proj", bookProject(), log);
        Version v1 = secured.commit(sid, "proj", Branch.DEFAULT, v0.id(), ops(1), log); // window: 1/3

        assertThrows(CommitRejectedException.class,
                () -> secured.commit(sid, "proj", Branch.DEFAULT, v0.id(), ops(1), log)); // stale base

        assertEquals(new QuotaUsage(1, 1), secured.windowQuotaUsage()); // the failed commit cost no window budget
        secured.commit(sid, "proj", Branch.DEFAULT, v1.id(), ops(2), log);
        assertEquals(new QuotaUsage(2, 3), secured.windowQuotaUsage());
    }
}
