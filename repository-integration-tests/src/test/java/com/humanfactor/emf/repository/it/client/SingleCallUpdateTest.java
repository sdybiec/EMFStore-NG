package com.humanfactor.emf.repository.it.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.api.UpdateSpan;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.protocol.RequestCounters;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * An update is one call, at the API, at the controller, and on the wire.
 *
 * <h2>Why this is three assertions and not one</h2>
 * An update used to be {@code headOf} + {@code getChanges}, and not because it wanted two answers:
 * {@code getChanges} takes an explicit {@code to} because its other callers are history queries with arbitrary
 * intervals, so an update spent a round trip fetching the argument for the next one. {@link UpdateSpan} returns the
 * pair, and {@code RepositoryEndpoint.update} defaults to the old composition so no existing implementation breaks.
 *
 * <p><b>That default is exactly what makes a single test insufficient.</b> A controller wired to the new call, over
 * a transport that never implemented the route, is silently back to two round trips and every functional assertion
 * still passes — the answers are identical, only the cost differs. This is the {@code testing-the-apparatus.md} §2.6
 * shape: an instrument that measures the fallback while being read as measuring the deployment. So the count is
 * asserted separately at the controller (how many endpoint calls) and on the wire (how many HTTP requests).
 *
 * <p>{@code HighLatencyTransportBenchmarkTest} asserts the same counts and is <em>opt-in</em> — it only runs under
 * {@code -Dvellum.bench=true}. A protocol invariant that is only checked when someone remembers a system property
 * is not checked, which is the other reason this exists.
 */
class SingleCallUpdateTest {

    private static final String PROJECT = "atlas";
    private static final ModelElementId NODE = ModelElementId.fromString("n0");
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private RepositoryHttpServer server;
    private RequestCounters counters;
    private URI baseUri;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        counters = new RequestCounters();
        server = new RepositoryHttpServer(secured, sessions, 0).withRequestCounters(counters).start();
        baseUri = URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    /**
     * The JSON port answers an update in <b>one HTTP request</b>, counted at the server.
     *
     * <p>The load-bearing assertion of the whole change, and the only one that can tell the new route from the
     * default composition: both return the same span, and only the request count says which one ran.
     */
    @Test
    void theJsonPortServesAnUpdateInOneRequest() {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login("alice", "pw");
        VersionId base = seed(client);
        VersionId head = advance(client, base);

        long before = counters.requests();
        UpdateSpan span = client.update(PROJECT, Branch.DEFAULT, base);
        long requests = counters.requests() - before;

        assertEquals(1, requests,
                "the JSON port took " + requests + " requests to answer one update; two means the client fell back "
                        + "to the RepositoryEndpoint default (headOf + getChanges) and the route it is supposed to "
                        + "be using is not wired");
        assertEquals(head, span.head(), "the update did not report the head it advanced to");
        assertEquals(1, span.operations().size(), "the update did not carry the operation that advanced the head");
        assertEquals("advanced", ((AttributeOperation) span.operations().get(0)).newValue());
    }

    /** An up-to-date caller still gets the head, in one request and with nothing to apply. */
    @Test
    void anUpToDateUpdateStillReportsTheHeadInOneRequest() {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login("alice", "pw");
        VersionId base = seed(client);

        long before = counters.requests();
        UpdateSpan span = client.update(PROJECT, Branch.DEFAULT, base);

        assertEquals(1, counters.requests() - before, "an up-to-date update must not cost more than a stale one");
        assertTrue(span.isUpToDate(), "a caller already at head was handed operations to apply");
        assertEquals(base, span.head(),
                "an up-to-date update returned no head; the version is meaningful even when the span is empty, "
                        + "because it is what tells a caller the server agrees about where it is");
    }

    /**
     * {@link SynchronizationController#update()} makes exactly one endpoint call, and it is the right one.
     *
     * <p>Counting alone would pass if the controller called {@code headOf} once and skipped the span, so the
     * recorded call names are asserted too.
     */
    @Test
    void theControllerMakesOneEndpointCallPerUpdate() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        VersionId base = service.share(PROJECT, seedProject(), LOG).id();
        service.commit(PROJECT, Branch.DEFAULT, base,
                new ChangePackage(List.of(new AttributeOperation(NODE, "title", null, "advanced")), LOG), LOG, "a");

        CountingEndpoint endpoint = new CountingEndpoint(service);
        ProjectSpace space = new ProjectSpace(PROJECT, seedProject(), base);
        UpdateResult result = new SynchronizationController(endpoint, space).update();

        assertEquals(UpdateResult.Status.UPDATED, result.status(), "the fixture did not actually update");
        assertEquals(List.of("update"), endpoint.calls,
                "an update must be one endpoint call: " + endpoint.calls + ". Two entries means the controller is "
                        + "still composing headOf + getChanges, or is reaching a transport that has not implemented "
                        + "the route and is falling through to the interface default");
        space.close();
    }

    /**
     * The default composition still works, so the addition is genuinely additive.
     *
     * <p>The counterpart of the assertion above, and the reason the interface method has a body at all: an
     * implementation that knows nothing of the new call — an old binding, a stub, a test double — must keep
     * working and keep returning the same answer. It costs two calls, which is what it cost before.
     */
    @Test
    void anEndpointThatDoesNotImplementTheRouteFallsBackToTheOldComposition() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        VersionId base = service.share(PROJECT, seedProject(), LOG).id();
        service.commit(PROJECT, Branch.DEFAULT, base,
                new ChangePackage(List.of(new AttributeOperation(NODE, "title", null, "advanced")), LOG), LOG, "a");

        CountingEndpoint endpoint = new CountingEndpoint(service);
        UpdateSpan viaDefault = endpoint.viaInterfaceDefault(PROJECT, Branch.DEFAULT, base);

        assertEquals(List.of("headOf", "getChanges"), endpoint.calls,
                "the interface default is meant to be the old two-call composition");
        assertEquals(1, viaDefault.operations().size());
        assertNotEquals(base, viaDefault.head(),
                "the default composition returned a stale head, so the fallback is not equivalent");
    }

    // ---- fixtures ----------------------------------------------------------------------------------------

    private static InMemoryProject seedProject() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(NODE, "Node"));
        return project;
    }

    private VersionId seed(RepositoryHttpClient client) {
        return client.share(PROJECT, seedProject(), LOG);
    }

    private VersionId advance(RepositoryHttpClient client, VersionId base) {
        return client.commit(PROJECT, Branch.DEFAULT, base,
                new ChangePackage(List.of(new AttributeOperation(NODE, "title", null, "advanced")), LOG), LOG);
    }

    /** Records which endpoint methods were called, so "one call" can be checked as a name and not only a number. */
    private static final class CountingEndpoint implements RepositoryEndpoint {

        private final RepositoryService delegate;
        private final List<String> calls = new ArrayList<>();

        CountingEndpoint(RepositoryService delegate) {
            this.delegate = delegate;
        }

        /** Reaches {@code RepositoryEndpoint}'s default explicitly, which an override otherwise hides. */
        UpdateSpan viaInterfaceDefault(String projectId, String branch, VersionId base) {
            calls.clear();
            return RepositoryEndpoint.super.update(projectId, branch, base);
        }

        @Override
        public UpdateSpan update(String projectId, String branch, VersionId base) {
            calls.add("update");
            return delegate.update(projectId, branch, base);
        }

        @Override
        public VersionId headOf(String projectId, String branch) {
            calls.add("headOf");
            return delegate.headOf(projectId, branch);
        }

        @Override
        public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
            calls.add("getChanges");
            return delegate.getChanges(projectId, from, to);
        }

        @Override
        public Version commit(String projectId, String branch, VersionId expectedBase,
                              ChangePackage changePackage, LogMessage log, String owner) {
            calls.add("commit");
            return delegate.commit(projectId, branch, expectedBase, changePackage, log, owner);
        }

        @Override
        public LockToken acquireLock(String projectId, String owner) {
            calls.add("acquireLock");
            return delegate.acquireLock(projectId, owner);
        }

        @Override
        public void releaseLock(String projectId, LockToken token) {
            calls.add("releaseLock");
            delegate.releaseLock(projectId, token);
        }
    }
}
