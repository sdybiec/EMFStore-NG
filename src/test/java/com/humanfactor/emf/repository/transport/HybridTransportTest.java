package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.transport.hessian.HybridRepositoryClient;
import com.humanfactor.emf.repository.transport.hessian.HybridRepositoryServer;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.server.CommitRejectedException;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.lock.LockManager.LockToken;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The hybrid transport end to end (spec §3.2, §14.7): a {@link HybridRepositoryClient} drives a
 * {@link HybridRepositoryServer} over real sockets, routing the small calls through Hessian RPC and
 * the bulk transfers through length-framed streaming — and both paths return the same results as the
 * in-process service. The stream threshold is set low so both routes are exercised.
 */
class HybridTransportTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");
    private final LogMessage log = new LogMessage("system", Instant.ofEpochSecond(1700, 42), "seed");

    private RepositoryService service;
    private HybridRepositoryServer server;
    private HybridRepositoryClient client;

    @BeforeEach
    void setUp() {
        service = new RepositoryService(new InMemoryPersistenceProvider());
        server = new HybridRepositoryServer(service, 0).start();
        client = new HybridRepositoryClient(URI.create("http://localhost:" + server.port()))
                .withStreamThreshold(2); // ≥2 operations streams; a 1-op commit uses RPC
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage ops(int count) {
        List<AbstractOperation> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(new AttributeOperation(book, "f" + i, null, "v" + i));
        }
        return new ChangePackage(list, log);
    }

    @Test
    void aTokenedCommitStreamsAndDeduplicatesOverTheHybrid() {
        // A tokened commit always streams (the RPC skeleton can't dispatch the tokened overload) and the
        // token rides the stream header frame, so a retry after a lost response dedups.
        VersionId base = service.share("proj", bookProject(), log).id();
        CommitToken token = CommitToken.create();

        // Even a 1-op commit streams when it carries a token.
        Version v1 = client.commit("proj", Branch.DEFAULT, base, ops(1), log, "alice", token);
        assertEquals("stream", client.lastCommitTransport(), "a tokened commit takes the streaming wire");

        // Retry with the SAME token against the now-stale base → deduplicated, no duplicate appended.
        Version retry = client.commit("proj", Branch.DEFAULT, base, ops(1), log, "alice", token);
        assertEquals(v1.id(), retry.id(), "same token dedups despite the stale base");
        assertEquals(2, service.getHistory("proj", Branch.DEFAULT).size(), "no duplicate version appended");

        // A null token still uses size-based routing: a 1-op commit goes over RPC.
        client.commit("proj", Branch.DEFAULT, v1.id(), ops(1), log, "bob", (CommitToken) null);
        assertEquals("rpc", client.lastCommitTransport(), "a token-less small commit still uses RPC");
    }

    @Test
    void smallCallsUseRpcAndLargeCommitsStream() {
        VersionId base = service.share("proj", bookProject(), log).id();

        assertEquals(base, client.headOf("proj", Branch.DEFAULT)); // RPC (small)

        Version v1 = client.commit("proj", Branch.DEFAULT, base, ops(1), log, "alice"); // 1 op → RPC
        assertEquals("rpc", client.lastCommitTransport());
        assertEquals(1, v1.sequence());

        Version v2 = client.commit("proj", Branch.DEFAULT, v1.id(), ops(3), log, "alice"); // 3 ops → stream
        assertEquals("stream", client.lastCommitTransport());
        assertEquals(2, v2.sequence());
        assertEquals(v2.id(), client.headOf("proj", Branch.DEFAULT));
    }

    @Test
    void theFullTaxonomyStreamsThroughCommitAndGetChanges() {
        VersionId base = service.share("proj", bookProject(), log).id();

        ModelElement ada = ModelElement.create(author, "Author");
        ada.setAttribute("name", "Ada");
        ada.setAttribute("works", 7);
        List<AbstractOperation> taxonomy = List.of(
                new AttributeOperation(book, "title", null, "EMF"),
                new CreateDeleteOperation(ada, false),
                new SingleReferenceOperation(book, "editor", null, author),
                new MultiReferenceOperation(book, "authors", true, 0, List.of(author)),
                new MReferenceMoveOperation(book, "authors", author, 0, 0),
                new CompositeOperation(List.of(
                        new AttributeOperation(book, "subtitle", null, "v1"),
                        new AttributeOperation(book, "subtitle", "v1", "v2"))));

        Version v1 = client.commit("proj", Branch.DEFAULT, base, new ChangePackage(taxonomy, log), log, "alice");
        assertEquals("stream", client.lastCommitTransport()); // 6 ops → streamed

        // getChanges always streams; the whole taxonomy round-trips through the framed change stream.
        assertEquals(taxonomy, client.getChanges("proj", base, v1.id()));
    }

    @Test
    void lockRoundTripsViaRpcAndAStaleStreamedCommitIsRejected() {
        VersionId base = service.share("proj", bookProject(), log).id();

        LockToken token = client.acquireLock("proj", "alice"); // RPC
        assertEquals("proj", token.projectId());
        client.releaseLock("proj", token); // RPC

        client.commit("proj", Branch.DEFAULT, base, ops(3), log, "alice"); // streamed, advances head
        // A stale streamed commit is rejected, and the error propagates through the frame protocol.
        assertThrows(CommitRejectedException.class,
                () -> client.commit("proj", Branch.DEFAULT, base, ops(3), log, "alice"));
    }
}
