package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.quota.InMemoryMetamodelTypeQuota;
import com.humanfactor.emf.repository.server.quota.MetamodelTypeQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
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
 * Per-metamodel-type quota enforced in the secured commit path (spec §4.1, §13.2, §14.7): each
 * operation is charged to the metamodel type (EClass) of the element it targets, so churn on one kind
 * of element is capped independently of another. Types are resolved both from the base version (for
 * edits to existing elements) and from elements created in the same commit.
 */
class SecuredMetamodelTypeQuotaEnforcementTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "edit");

    private SessionManager sessions;
    private SecuredRepositoryService secured;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy())
                .withMetamodelTypeQuota(InMemoryMetamodelTypeQuota.ofMaxOperations(3)); // 3 ops per type
    }

    private SessionId login() {
        return sessions.login(new Credentials("alice", "pw")).id();
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book")); // a Book element in the base
        return p;
    }

    private AttributeOperation attr(ModelElementId id, String feature) {
        return new AttributeOperation(id, feature, null, "v");
    }

    private CreateDeleteOperation createAuthor() {
        return new CreateDeleteOperation(ModelElement.create(author, "Author"), false);
    }

    private ChangePackage cp(List<AbstractOperation> ops) {
        return new ChangePackage(ops, log);
    }

    @Test
    void editsToAnExistingElementAreChargedToItsBaseResolvedType() {
        SessionId sid = login();
        Version v0 = secured.share(sid, "proj", bookProject(), log);

        // Two edits to `book` (type Book, resolved from the base version).
        Version v1 = secured.commit(sid, "proj", Branch.DEFAULT, v0.id(),
                cp(List.of(attr(book, "title"), attr(book, "subtitle"))), log);
        assertEquals(new QuotaUsage(1, 2), secured.metamodelTypeQuotaUsage("Book"));

        // Two more Book edits would push Book to 4 > 3 → rejected on the Book budget.
        assertThrows(MetamodelTypeQuotaExceededException.class, () -> secured.commit(sid, "proj",
                Branch.DEFAULT, v1.id(), cp(List.of(attr(book, "a"), attr(book, "b"))), log));
        assertEquals(new QuotaUsage(1, 2), secured.metamodelTypeQuotaUsage("Book")); // unchanged
    }

    @Test
    void creatingAndEditingANewElementChargesItsCreatedInCommitType() {
        SessionId sid = login();
        Version v0 = secured.share(sid, "proj", bookProject(), log);

        // Create an Author and edit it in the same commit: both ops → type Author (from the commit).
        secured.commit(sid, "proj", Branch.DEFAULT, v0.id(),
                cp(List.of(createAuthor(), attr(author, "name"))), log);

        assertEquals(new QuotaUsage(1, 2), secured.metamodelTypeQuotaUsage("Author"));
        assertEquals(new QuotaUsage(0, 0), secured.metamodelTypeQuotaUsage("Book")); // Book untouched
    }

    @Test
    void oneTypeIsCappedWhileAnotherHasRoom() {
        SessionId sid = login();
        Version v0 = secured.share(sid, "proj", bookProject(), log);
        Version v1 = secured.commit(sid, "proj", Branch.DEFAULT, v0.id(),
                cp(List.of(attr(book, "t1"), attr(book, "t2"), attr(book, "t3"))), log); // Book: 3/3 (full)

        // Book is exhausted → any further Book edit is rejected...
        assertThrows(MetamodelTypeQuotaExceededException.class, () -> secured.commit(sid, "proj",
                Branch.DEFAULT, v1.id(), cp(List.of(attr(book, "t4"))), log));

        // ...but a brand-new Author has its own full budget.
        secured.commit(sid, "proj", Branch.DEFAULT, v1.id(), cp(List.of(createAuthor())), log);
        assertEquals(new QuotaUsage(1, 3), secured.metamodelTypeQuotaUsage("Book"));
        assertEquals(new QuotaUsage(1, 1), secured.metamodelTypeQuotaUsage("Author"));
    }

    @Test
    void aRejectedCommitConsumesNoMetamodelTypeQuota() {
        SessionId sid = login();
        Version v0 = secured.share(sid, "proj", bookProject(), log);
        Version v1 = secured.commit(sid, "proj", Branch.DEFAULT, v0.id(), cp(List.of(attr(book, "t1"))), log);

        // Stale-base commit is rejected by optimistic concurrency — its Book reservation must refund.
        assertThrows(CommitRejectedException.class, () -> secured.commit(sid, "proj",
                Branch.DEFAULT, v0.id(), cp(List.of(attr(book, "t2"))), log));

        assertEquals(new QuotaUsage(1, 1), secured.metamodelTypeQuotaUsage("Book"));
        secured.commit(sid, "proj", Branch.DEFAULT, v1.id(), cp(List.of(attr(book, "t3"), attr(book, "t4"))), log);
        assertEquals(new QuotaUsage(2, 3), secured.metamodelTypeQuotaUsage("Book"));
    }
}
