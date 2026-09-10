package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.it.server.DyingDataSource;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.commit.JdbcCommitCoordinator;
import com.humanfactor.emf.repository.server.lock.JdbcLockStore;
import com.humanfactor.emf.repository.server.lock.LockManager;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import javax.net.ssl.SSLContext;
import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

/**
 * A datastore that has stopped working does not report itself to clients as a stale base.
 *
 * <h2>The defect this pins, and why the earlier stand-in stopped pinning it</h2>
 * {@code statusFor} once read {@code CommitRejectedException || IllegalStateException -> 409}, and the client maps
 * every 409 back to {@code CommitRejectedException}. The two throws that made that dangerous are infrastructure,
 * not protocol:
 *
 * <pre>
 *   JdbcLockStore         throws IllegalStateException("jdbc lock acquire failed", e)
 *   JdbcCommitCoordinator throws IllegalStateException("jdbc commit coordinator failed for " + projectId, e)
 * </pre>
 *
 * <p>So a database outage arrived at a client claiming its base was stale — and the client's answer to that is to
 * update and rebase and try again. A {@code push} loop would spend its whole budget hammering a dead datastore and
 * then report contention.
 *
 * <p>The first test of this used a duplicate {@code share} as the stand-in, because that also raised a bare
 * {@code IllegalStateException} and needed no broken database. Then the duplicate-create case got a domain type of
 * its own ({@code AlreadyExistsException}) and stopped being an {@code IllegalStateException} at all, so the
 * stand-in quietly stopped standing in — the falsification manifest caught it as a stale row on the next build.
 * This drives the real thing instead: a node whose {@code DataSource} dies mid-life, which is the scenario the rule
 * exists for and cannot rot away from it.
 *
 * <p>Asserted negatively — <em>not</em> a {@code CommitRejectedException} — rather than naming the replacement.
 * What a caller must be able to rely on is that a failure which is not a rejected commit does not claim to be one;
 * pinning the exact type here would freeze a 500-vs-503 decision this test has no opinion about.
 */
class DatastoreOutageIsNotAStaleBaseTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final LogMessage LOG = new LogMessage("alice", Instant.EPOCH, "seed");

    private static InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(BOOK, "Book"));
        return p;
    }

    @Test
    void aNodeWhoseDatabaseDiesDoesNotTellItsClientToUpdate() throws Exception {
        JdbcDataSource h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:outage-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        DyingDataSource dying = new DyingDataSource(h2);

        SSLContext tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        // The JDBC coordinator and lock store are the point: they are the two components that raise a bare
        // IllegalStateException when the database stops answering, and the commit path runs through both. A node
        // wired only with a JdbcPersistenceProvider does NOT exercise this — that provider wraps SQLException in
        // its own PersistenceException, so an earlier version of this test drove a failure that was never an
        // IllegalStateException, and restoring the defect left it green. A test that cannot fail when the defect
        // is put back is not evidence of anything.
        RepositoryService service = new RepositoryService(new JdbcPersistenceProvider((DataSource) dying))
                .withCommitCoordinator(new JdbcCommitCoordinator((DataSource) dying))
                .withLockManager(new LockManager(new JdbcLockStore((DataSource) dying)));
        SecuredRepositoryService secured =
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());

        RepositoryHttpServer server = new RepositoryHttpServer(secured, sessions, 0, tls).start();
        try {
            RepositoryHttpClient alice = RepositoryHttpClient.https(
                    URI.create("https://localhost:" + server.port()), tls);
            alice.login("alice", "pw");
            VersionId base = alice.share("p", bookProject(), LOG);

            dying.arm(1); // the node's whole database access stops, mid-life, as a dead process does

            ChangePackage cp = new ChangePackage(List.of(new AttributeOperation(BOOK, "title", null, "A")), LOG);
            RuntimeException failure = assertThrows(RuntimeException.class,
                    () -> alice.commit("p", Branch.DEFAULT, base, cp, LOG));

            assertFalse(failure instanceof CommitRejectedException,
                    "a dead datastore reached the client as CommitRejectedException, which means 'your base is "
                            + "stale — update and retry'. A client that believes that will rebase and re-commit "
                            + "against a database that is not answering, spend its whole retry budget, and then "
                            + "report contention for an outage. Was: " + failure);
        } finally {
            server.stop();
        }
    }
}
