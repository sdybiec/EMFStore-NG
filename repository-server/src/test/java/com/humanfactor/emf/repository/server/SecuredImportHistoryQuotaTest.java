package com.humanfactor.emf.repository.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.api.quota.ProjectQuotaExceededException;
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
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.quota.InMemoryProjectQuota;
import com.humanfactor.emf.repository.version.Branch;

/**
 * An imported history is charged against the node's budgets, like the work it is.
 *
 * <h2>What was free</h2>
 * {@code commit} reserves against eight quotas before applying and confirms only if the commit lands.
 * {@code importHistory} reserved against none — so a caller sitting at their commit ceiling could export a
 * project and re-import it, as many times as they liked, and land arbitrarily many versions for nothing. Not a
 * Hessian gap and not new; it simply had never been asked, because {@code share} bypasses the quotas too and
 * lands exactly one root version, which makes the two look like the same decision. They are not: an import
 * lands a whole graph.
 *
 * <h2>Four of the eight, and why the other four are absent rather than forgotten</h2>
 * Identity, tenant, project and the repository-wide window are all well defined for a project that does not
 * exist yet. The rest are not. {@code branch} is keyed per branch and an import creates several at once;
 * {@code role} is keyed on the caller's role in a project they have no role in until the import grants them
 * owner; and the operation-type and metamodel-type quotas classify operations against a base version an import
 * has no base for. <b>Charging a made-up subject would be worse than not charging</b>, because the number would
 * then look enforced.
 */
class SecuredImportHistoryQuotaTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "edit");

    private SessionManager sessions;
    private SecuredRepositoryService secured;
    private InMemoryProjectQuota projectQuota;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        sessions = new SessionManager(users);
        projectQuota = InMemoryProjectQuota.ofMaxOperations(3); // each project caps at 3 operations
        // Attached by each case *after* it has seeded the source project, so building the bundle does not spend
        // the budget the import is being measured against. The quota under test is the destination's.
        secured = new SecuredRepositoryService(new RepositoryService(new InMemoryPersistenceProvider()),
                sessions, new AclAuthorizationStrategy());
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

    /** A bundle whose operations fit the destination's budget imports, and is charged for what it landed. */
    @Test
    void anImportThatFitsIsAppliedAndCharged() {
        SessionId alice = login();
        InMemoryProject seed = new InMemoryProject();
        seed.addElement(ModelElement.create(book, "Book"));
        secured.share(alice, "source", seed, log);
        secured.commit(alice, "source", Branch.DEFAULT, secured.headOf(alice, "source", Branch.DEFAULT),
                ops(2), log);
        byte[] bundle = secured.exportHistory(alice, "source");
        secured.withProjectQuota(projectQuota);

        secured.importHistory(alice, "destination", bundle);

        assertEquals(secured.headOf(alice, "source", Branch.DEFAULT),
                secured.headOf(alice, "destination", Branch.DEFAULT), "the import must have landed");
        assertTrue(projectQuota.usage("destination").operations() >= 2,
                "the imported operations were charged to nothing — a budget that an import walks past is not a "
                        + "budget, and the same bundle can be re-imported without limit");
    }

    /**
     * ...and one that does not fit is refused, having landed nothing.
     *
     * <p>The paired half. A quota that refuses <em>after</em> applying would satisfy the case above and be
     * worthless: the check has to precede the work, which is why the count is taken by decoding the bundle
     * rather than by asking the repository afterwards.
     */
    @Test
    void anImportOverTheBudgetIsRefusedAndLandsNothing() {
        SessionId alice = login();
        InMemoryProject seed = new InMemoryProject();
        seed.addElement(ModelElement.create(book, "Book"));
        secured.share(alice, "source", seed, log);
        secured.commit(alice, "source", Branch.DEFAULT, secured.headOf(alice, "source", Branch.DEFAULT),
                ops(3), log);
        secured.commit(alice, "source", Branch.DEFAULT, secured.headOf(alice, "source", Branch.DEFAULT),
                ops(3), log);
        byte[] bundle = secured.exportHistory(alice, "source"); // six operations, against a cap of three
        secured.withProjectQuota(projectQuota);

        assertThrows(ProjectQuotaExceededException.class,
                () -> secured.importHistory(alice, "destination", bundle),
                "an import past the project ceiling must be refused, as a commit of the same size would be");

        assertThrows(RuntimeException.class, () -> secured.headOf(alice, "destination", Branch.DEFAULT),
                "the refused import must have created nothing");
        assertEquals(0, projectQuota.usage("destination").operations(),
                "a refused import must be charged nothing, exactly as a rejected commit is refunded");
    }
}
