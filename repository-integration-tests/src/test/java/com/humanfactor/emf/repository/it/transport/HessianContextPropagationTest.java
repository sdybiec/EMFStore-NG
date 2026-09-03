package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.logging.CorrelationContext;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.event.NotificationTransport;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.SessionScopedRepository;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.tracing.SpanContext;
import com.humanfactor.emf.repository.tracing.TraceContext;
import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.hessian.server.JettyHessianServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * A caller's correlation id and trace reach the server thread over the Hessian port, as they do over JSON.
 *
 * <p>Not a coverage gap: the client sent neither header and the servlets bound neither context, so a call over
 * this port arrived with no correlation id and started a trace of its own. Nothing malfunctioned — the work was
 * done correctly, and only became unfindable afterwards. That is the whole failure mode: it costs nothing until
 * someone is reconstructing an incident across the fleet, and then the Hessian half of the story is missing and
 * the reason it is missing is not visible from anything that failed.
 *
 * <p>Observed the way {@code CorrelationPropagationTest} observes it on the JSON port — a notification transport
 * that records what the server thread sees at the moment it does the work — because that is the question worth
 * asking. A header the server merely receives proves nothing; what matters is whether the context is bound
 * around the code that logs, audits and emits spans.
 */
class HessianContextPropagationTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final LogMessage LOG = new LogMessage("alice", Instant.EPOCH, "edit");

    private final AtomicReference<String> serverCorrelationId = new AtomicReference<>();
    private final AtomicReference<String> serverTraceId = new AtomicReference<>();

    private JettyHessianServer server;
    private VellumHessianClient vellum;
    private VersionId base;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);

        // Captures what the server thread sees while it is doing the commit, not what arrived on the socket.
        NotificationTransport capture = new NotificationTransport() {
            @Override
            public void publish(VersionEvent event) {
                serverCorrelationId.set(CorrelationContext.correlationId());
                serverTraceId.set(TraceContext.current().traceId());
            }

            @Override
            public void subscribe(String projectId, Consumer<VersionEvent> listener) {
                // Unused: this test only observes the publish path.
            }
        };
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(capture);
        SecuredRepositoryService secured =
                new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());
        server = new JettyHessianServer(
                SessionScopedRepository.resolver(secured), EmbeddedServerPolicy.none(), 0).start();

        vellum = new VellumHessianClient(URI.create("http://localhost:" + server.port()))
                .useSession(sessions.login(new Credentials("alice", "pw")).id().value());
        InMemoryProject seed = new InMemoryProject();
        seed.addElement(ModelElement.create(BOOK, "Book"));
        base = vellum.projects().share("proj", seed, LOG, null, null).id();
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void theCallersCorrelationIdReachesTheServerThread() {
        try (CorrelationContext.Scope s = CorrelationContext.begin("trace-42")) {
            vellum.sync().commit("proj", Branch.DEFAULT, base, edit("EMF"), LOG, null);
        }
        assertEquals("trace-42", serverCorrelationId.get(), "the server thread saw the caller's correlation id");
    }

    @Test
    void theCallersTraceIsContinuedRatherThanRestarted() {
        SpanContext clientTrace = SpanContext.root();
        try (TraceContext.Scope s = TraceContext.begin(clientTrace.toTraceparent())) {
            vellum.sync().commit("proj", Branch.DEFAULT, base, edit("EMF"), LOG, null);
        }
        assertEquals(clientTrace.traceId(), serverTraceId.get(), "the server continued the caller's trace");
    }

    /**
     * A caller outside any scope still leaves the server with both. The client stamps a freshly minted id rather
     * than omitting the header, so there is no such thing as a request the logs cannot name — which is the point
     * of the id, and the case a client would otherwise silently skip.
     */
    @Test
    void aCallerWithNoScopeOfItsOwnStillGivesTheServerBoth() {
        assertNull(CorrelationContext.correlationId(), "no ambient scope in this test thread");

        vellum.sync().commit("proj", Branch.DEFAULT, base, edit("EMF"), LOG, null);

        assertNotNull(serverCorrelationId.get(), "the server has a correlation id regardless");
        assertNotNull(serverTraceId.get(), "...and a trace");
    }

    /** Each call carries its own context: an id captured once at construction would pin every later call to it. */
    @Test
    void eachCallCarriesItsOwnCorrelationIdRatherThanTheFirstOnes() {
        try (CorrelationContext.Scope first = CorrelationContext.begin("first-call")) {
            vellum.sync().headOf("proj", Branch.DEFAULT);
        }
        try (CorrelationContext.Scope second = CorrelationContext.begin("second-call")) {
            vellum.sync().commit("proj", Branch.DEFAULT, base, edit("EMF"), LOG, null);
        }
        assertEquals("second-call", serverCorrelationId.get(), "the second call carried its own id");
        assertNotEquals("first-call", serverCorrelationId.get());
    }

    private static ChangePackage edit(String value) {
        return new ChangePackage(
                List.of(new AttributeOperation(BOOK, "title", null, value)), LOG);
    }
}
