package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient;
import com.humanfactor.emf.repository.transport.hessian.client.HybridRepositoryClient;
import com.humanfactor.emf.repository.transport.hessian.client.RemoteRepositoryService;
import com.humanfactor.emf.repository.transport.hessian.server.HessianRepositoryServer;
import com.humanfactor.emf.repository.transport.hessian.server.HessianRpcServer;
import com.humanfactor.emf.repository.transport.hessian.server.HybridRepositoryServer;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * A client's declared metamodel id reaches the server over <b>every</b> transport that can carry it, and is
 * refused there when it is not the project's.
 *
 * <h2>Why a round trip per wire, rather than one service-level test</h2>
 * The service-level rules are pinned in {@code MetamodelSkewAtTheCommitSeamTest}; what cannot be pinned there is
 * that the declaration <em>arrives</em>. A capability silently dropped by a transport is this codebase's most
 * expensive recurring defect, and it has happened to this exact argument position before: the commit idempotency
 * token was a {@code default} on {@link com.humanfactor.emf.repository.api.RepositoryEndpoint} that
 * {@code HessianRpcClient} inherited, so the call resolved on the client's own stack, the token never left the
 * JVM, and spec §14.3's exactly-once became at-least-once over that port with <em>nothing failing anywhere</em>.
 * The defect's whole character is that every test stays green.
 *
 * <p>So each arm here drives a real client against a real server over real sockets and asserts both halves:
 *
 * <ul>
 *   <li><b>A mismatched declaration is refused</b>, with {@code METAMODEL_SKEW} surviving as the reason. Only a
 *       declaration that crossed the wire can be refused on the far side, so this is the arrival proof — and the
 *       reason surviving is a second claim, since every transport encodes it as its own token.</li>
 *   <li><b>A matching declaration commits.</b> Without this, an arm would pass just as well if the transport
 *       refused every declared commit, which is the opposite failure and equally wrong.</li>
 * </ul>
 *
 * <p>The HTTP arm runs both the buffered and the streaming commit, because the declaration rides a header rather
 * than the body precisely so the streaming path can carry it; a body field would have to be parsed before the
 * stream could be refused. The hybrid arm commits over the streaming route for the same reason the tokened
 * commit does: the RPC skeleton dispatches a fixed set of overloads, and the stream header frame is where a
 * neutral field belongs.
 */
class ADeclaredMetamodelSurvivesEveryTransportTest {

    private static final String PROJECT = "library";
    private static final String MINE = "http://example.org/library/2.0.0";
    private static final String THEIRS = "http://example.org/library/1.1.0";
    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final LogMessage LOG = new LogMessage("alice", Instant.EPOCH, "edit");

    private static InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(BOOK, "Book"));
        return p;
    }

    /** {@code count} operations, so an arm can cross a stream threshold on demand. */
    private static ChangePackage retitle(String to, int count) {
        List<AbstractOperation> ops = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ops.add(new AttributeOperation(BOOK, "title" + i, null, to));
        }
        return new ChangePackage(ops, LOG);
    }

    private static void assertSkew(CommitRejectedException refused, String wire) {
        assertEquals(CommitRejectedException.Reason.METAMODEL_SKEW, refused.reason(),
                "the declaration did not reach the server over " + wire + ", or its refusal reason did not "
                        + "survive the trip back — a client told to update or wait will loop forever");
    }

    @Nested
    class Over_the_json_http_wire {

        private SSLContext tls;
        private RepositoryHttpServer server;
        private URI baseUri;

        @BeforeEach
        void setUp() throws Exception {
            tls = Tls.fromKeyStore(
                    Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
            InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
            SessionManager sessions = new SessionManager(users);
            SecuredRepositoryService secured = new SecuredRepositoryService(
                    new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
            server = new RepositoryHttpServer(secured, sessions, 0, tls).start();
            baseUri = URI.create("https://localhost:" + server.port());
        }

        @AfterEach
        void tearDown() {
            if (server != null) {
                server.stop();
            }
        }

        private RepositoryHttpClient signedIn() {
            RepositoryHttpClient client = RepositoryHttpClient.https(baseUri, tls);
            client.login("alice", "pw");
            return client;
        }

        @Test
        void a_buffered_commit_carries_the_declaration() {
            RepositoryHttpClient client = signedIn();
            VersionId base = client.share(PROJECT, bookProject(), LOG, MINE);

            Version ok = client.commitDeclaring(PROJECT, Branch.DEFAULT, base, retitle("ok", 1), LOG, "alice",
                    null, MINE);
            assertEquals(ok.id(), client.headOf(PROJECT, Branch.DEFAULT));

            assertSkew(assertThrows(CommitRejectedException.class,
                    () -> client.commitDeclaring(PROJECT, Branch.DEFAULT, ok.id(), retitle("no", 1), LOG, "alice",
                            null, THEIRS)), "the buffered JSON commit");
            assertEquals(ok.id(), client.headOf(PROJECT, Branch.DEFAULT), "the refused commit still landed");
        }

        /**
         * The streaming commit, which is the arm the header exists for: its body is NDJSON, so a declaration
         * carried in the body would be read only after the operations had begun to arrive.
         */
        @Test
        void a_streamed_commit_carries_it_too() {
            RepositoryHttpClient client = signedIn();
            client.withStreamThreshold(2); // ≥2 operations streams
            VersionId base = client.share(PROJECT, bookProject(), LOG, MINE);

            Version ok = client.commitDeclaring(PROJECT, Branch.DEFAULT, base, retitle("ok", 4), LOG, "alice",
                    null, MINE);
            assertEquals(ok.id(), client.headOf(PROJECT, Branch.DEFAULT));

            assertSkew(assertThrows(CommitRejectedException.class,
                    () -> client.commitDeclaring(PROJECT, Branch.DEFAULT, ok.id(), retitle("no", 4), LOG, "alice",
                            null, THEIRS)), "the streamed NDJSON commit");
        }

        /**
         * A share through the EMF client's HTTP connection records the declared id: the declaration crosses the
         * wire on the share as well as on the commit.
         */
        @Test
        void a_declared_emf_share_records_the_id() {
            org.eclipse.emf.ecore.EPackage library = org.eclipse.emf.ecore.EcoreFactory.eINSTANCE.createEPackage();
            library.setName("library");
            library.setNsPrefix("lib");
            library.setNsURI("http://example.org/transport/declared-share");
            org.eclipse.emf.ecore.EClass book = org.eclipse.emf.ecore.EcoreFactory.eINSTANCE.createEClass();
            book.setName("Book");
            library.getEClassifiers().add(book);
            RepositoryHttpClient client = signedIn();

            com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace
                    .of(com.humanfactor.emf.repository.client.workspace.ServerConnection.http(client))
                    .declaring(MINE).share(PROJECT, bookProject(), library, "seed").close();

            assertEquals(MINE, client.metamodelOf(PROJECT));
        }

        /** And an undeclared client over the same wire is untouched — no header, no check, today's behaviour. */
        @Test
        void and_an_undeclared_commit_is_unaffected() {
            RepositoryHttpClient client = signedIn();
            VersionId base = client.share(PROJECT, bookProject(), LOG, MINE);

            Version ok = client.commit(PROJECT, Branch.DEFAULT, base, retitle("ok", 1), LOG, "alice");

            assertEquals(ok.id(), client.headOf(PROJECT, Branch.DEFAULT));
        }
    }

    @Nested
    class Over_the_hessian_map_wire {

        private RepositoryService service;
        private HessianRepositoryServer server;
        private RemoteRepositoryService client;

        @BeforeEach
        void setUp() {
            service = new RepositoryService(new InMemoryPersistenceProvider());
            server = new HessianRepositoryServer(service, 0).start();
            client = RemoteRepositoryService.of(URI.create("http://localhost:" + server.port()));
        }

        @AfterEach
        void tearDown() {
            if (server != null) {
                server.stop();
            }
        }

        @Test
        void the_declaration_travels_as_one_more_request_field() {
            VersionId base = service.share(PROJECT, bookProject(), LOG, MINE).id();

            Version ok = client.commitDeclaring(PROJECT, Branch.DEFAULT, base, retitle("ok", 1), LOG, "alice",
                    null, MINE);
            assertEquals(ok.id(), client.headOf(PROJECT, Branch.DEFAULT));

            assertSkew(assertThrows(CommitRejectedException.class,
                    () -> client.commitDeclaring(PROJECT, Branch.DEFAULT, ok.id(), retitle("no", 1), LOG, "alice",
                            null, THEIRS)), "the Hessian map wire");
        }

        /**
         * The server reads the field on <em>every</em> commit, declared or not, by routing the one handler
         * through {@code commitDeclaring} — whose contract makes a null declaration the plain commit. So an
         * older client, which sends no such field, is unaffected rather than unchecked by accident.
         */
        @Test
        void and_a_client_that_sends_no_such_field_still_commits() {
            VersionId base = service.share(PROJECT, bookProject(), LOG, MINE).id();

            Version ok = client.commit(PROJECT, Branch.DEFAULT, base, retitle("ok", 1), LOG, "alice");

            assertEquals(ok.id(), client.headOf(PROJECT, Branch.DEFAULT));
        }
    }

    @Nested
    class Over_hessian_rpc {

        private RepositoryService service;
        private HessianRpcServer server;
        private HessianRpcClient client;

        @BeforeEach
        void setUp() {
            service = new RepositoryService(new InMemoryPersistenceProvider());
            server = new HessianRpcServer(service, 0).start();
            client = new HessianRpcClient(URI.create("http://localhost:" + server.port()));
        }

        @AfterEach
        void tearDown() {
            if (server != null) {
                server.stop();
            }
        }

        /**
         * The dialect the dropped-token defect lived in. The stub must override {@code commitDeclaring} and
         * delegate to its proxy; inheriting the default would resolve on the client and refuse every declared
         * commit over this port without the server ever hearing about it.
         */
        @Test
        void the_hand_written_stub_marshals_the_declaration_rather_than_resolving_it() {
            VersionId base = service.share(PROJECT, bookProject(), LOG, MINE).id();

            Version ok = client.commitDeclaring(PROJECT, Branch.DEFAULT, base, retitle("ok", 1), LOG, "alice",
                    null, MINE);
            assertEquals(ok.id(), client.headOf(PROJECT, Branch.DEFAULT));

            assertSkew(assertThrows(CommitRejectedException.class,
                    () -> client.commitDeclaring(PROJECT, Branch.DEFAULT, ok.id(), retitle("no", 1), LOG, "alice",
                            null, THEIRS)), "the Hessian RPC dialect");
        }
    }

    @Nested
    class Over_the_hybrid {

        private RepositoryService service;
        private HybridRepositoryServer server;
        private HybridRepositoryClient client;

        @BeforeEach
        void setUp() {
            service = new RepositoryService(new InMemoryPersistenceProvider());
            server = new HybridRepositoryServer(service, 0).start();
            client = new HybridRepositoryClient(URI.create("http://localhost:" + server.port()))
                    .withStreamThreshold(2);
        }

        @AfterEach
        void tearDown() {
            if (server != null) {
                server.stop();
            }
        }

        /**
         * A declared commit takes the streaming route whatever its size — the same choice a tokened commit
         * makes, and for the same reason: the stream header frame carries neutral fields, and the alternative
         * is a wire that cannot carry the declaration at all.
         */
        @Test
        void a_declared_commit_takes_the_wire_that_can_carry_it() {
            VersionId base = service.share(PROJECT, bookProject(), LOG, MINE).id();

            Version ok = client.commitDeclaring(PROJECT, Branch.DEFAULT, base, retitle("ok", 1), LOG, "alice",
                    null, MINE);
            assertEquals("stream", client.lastCommitTransport(),
                    "a one-operation declared commit took the RPC route, which cannot carry the declaration");
            assertEquals(ok.id(), client.headOf(PROJECT, Branch.DEFAULT));

            assertSkew(assertThrows(CommitRejectedException.class,
                    () -> client.commitDeclaring(PROJECT, Branch.DEFAULT, ok.id(), retitle("no", 1), LOG, "alice",
                            null, THEIRS)), "the hybrid streaming wire");
        }

        /** An undeclared commit keeps the ordinary size-based routing, so nothing about today's traffic moves. */
        @Test
        void and_an_undeclared_one_keeps_the_size_based_routing() {
            VersionId base = service.share(PROJECT, bookProject(), LOG, MINE).id();

            client.commitDeclaring(PROJECT, Branch.DEFAULT, base, retitle("ok", 1), LOG, "alice", null, null);

            assertEquals("rpc", client.lastCommitTransport(),
                    "a small undeclared commit was diverted to the streaming wire");
        }
    }
}
