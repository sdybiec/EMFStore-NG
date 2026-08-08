package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.quota.InMemoryOperationTypeQuota;
import com.humanfactor.emf.repository.server.quota.OperationTypeQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.humanfactor.emf.repository.api.CommitRejectedException;

/**
 * Per-operation-type quota enforced in the secured commit path (spec §4.2, §13.2, §14.7): a commit
 * is charged against a budget per kind of operation it carries, so one type (e.g. create/delete) can
 * be capped independently of another (e.g. attribute edits). Composites are flattened to their
 * leaves, and a rejected commit refunds every type it touched.
 */
class SecuredOperationTypeQuotaEnforcementTest {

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
                .withOperationTypeQuota(InMemoryOperationTypeQuota.ofMaxOperations(3)); // 3 ops per type
    }

    private SessionId login() {
        return sessions.login(new Credentials("alice", "pw")).id();
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private AttributeOperation attr(String feature, String value) {
        return new AttributeOperation(book, feature, null, value);
    }

    private CreateDeleteOperation createDelete(String id) {
        return new CreateDeleteOperation(ModelElement.create(ModelElementId.fromString(id), "Node"), false);
    }

    private ChangePackage cp(List<AbstractOperation> ops) {
        return new ChangePackage(ops, log);
    }

    @Test
    void eachOperationTypeIsCappedIndependently() {
        SessionId sid = login();
        Version v0 = secured.share(sid, "proj", bookProject(), log);

        // A mixed commit: 2 attribute edits + 1 create → charges AttributeOperation 2, CreateDelete 1.
        Version v1 = secured.commit(sid, "proj", Branch.DEFAULT, v0.id(),
                cp(List.of(attr("title", "A"), attr("subtitle", "B"), createDelete("n1"))), log);
        assertEquals(new QuotaUsage(1, 2), secured.operationTypeQuotaUsage("AttributeOperation"));
        assertEquals(new QuotaUsage(1, 1), secured.operationTypeQuotaUsage("CreateDeleteOperation"));

        // 3 more creates would push CreateDeleteOperation to 4 > 3 → rejected on the type budget...
        assertThrows(OperationTypeQuotaExceededException.class, () -> secured.commit(sid, "proj",
                Branch.DEFAULT, v1.id(), cp(List.of(createDelete("n2"), createDelete("n3"), createDelete("n4"))), log));

        // ...while the attribute budget still has room (2 of 3 used): one more attribute edit lands.
        secured.commit(sid, "proj", Branch.DEFAULT, v1.id(), cp(List.of(attr("blurb", "C"))), log);
        assertEquals(new QuotaUsage(2, 3), secured.operationTypeQuotaUsage("AttributeOperation"));
        assertEquals(new QuotaUsage(1, 1), secured.operationTypeQuotaUsage("CreateDeleteOperation")); // unchanged
    }

    @Test
    void compositesAreFlattenedToTheirLeafTypes() {
        SessionId sid = login();
        Version v0 = secured.share(sid, "proj", bookProject(), log);

        // A composite of 2 attribute edits counts as 2 AttributeOperation leaves, not 1 composite.
        Version v1 = secured.commit(sid, "proj", Branch.DEFAULT, v0.id(),
                cp(List.of(new CompositeOperation(List.of(attr("a", "1"), attr("b", "2"))))), log);
        assertEquals(new QuotaUsage(1, 2), secured.operationTypeQuotaUsage("AttributeOperation"));

        // Only 1 attribute op remains in the budget of 3 → a 2-leaf composite is rejected.
        assertThrows(OperationTypeQuotaExceededException.class, () -> secured.commit(sid, "proj",
                Branch.DEFAULT, v1.id(),
                cp(List.of(new CompositeOperation(List.of(attr("c", "3"), attr("d", "4"))))), log));
    }

    @Test
    void aRejectedCommitRefundsEveryTypeItTouched() {
        SessionId sid = login();
        Version v0 = secured.share(sid, "proj", bookProject(), log);
        Version v1 = secured.commit(sid, "proj", Branch.DEFAULT, v0.id(), cp(List.of(attr("title", "A"))), log);

        // Stale-base commit carrying two types is rejected — both type reservations must refund.
        assertThrows(CommitRejectedException.class, () -> secured.commit(sid, "proj",
                Branch.DEFAULT, v0.id(), cp(List.of(attr("x", "B"), createDelete("n1"))), log));

        assertEquals(new QuotaUsage(1, 1), secured.operationTypeQuotaUsage("AttributeOperation"));
        assertEquals(new QuotaUsage(0, 0), secured.operationTypeQuotaUsage("CreateDeleteOperation"));
    }
}
