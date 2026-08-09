package com.humanfactor.emf.repository.transport.hessian;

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
import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.Serializable;
import java.net.URI;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.transport.hessian.client.RemoteRepositoryService;
import com.humanfactor.emf.repository.transport.hessian.server.HessianRepositoryServer;

/**
 * A real client↔server round trip over the Hessian binary transport (spec §3.2, §14.7): a
 * {@link RemoteRepositoryService} drives a {@link HessianRepositoryServer} over genuine sockets, with
 * the operation taxonomy and repository types carried as {@link WireCodec} maps in a Hessian-2 binary
 * body. Nothing is faked — actual HTTP, actual Hessian encoding — and the type-allowlist guard is
 * exercised directly.
 */
class HessianTransportTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");
    private final LogMessage log = new LogMessage("system", Instant.EPOCH, "seed");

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

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    @Test
    void commitHeadOfAndGetChangesRoundTripOverHessian() {
        VersionId base = service.share("proj", bookProject(), log).id(); // set up in-process
        assertEquals(base, client.headOf("proj", Branch.DEFAULT));

        ChangePackage cp = new ChangePackage(List.of(new AttributeOperation(book, "title", null, "EMF")), log);
        Version committed = client.commit("proj", Branch.DEFAULT, base, cp, log, "alice");

        assertEquals(1, committed.sequence());
        assertEquals(committed.id(), client.headOf("proj", Branch.DEFAULT));
        assertEquals(cp.operations(), client.getChanges("proj", base, committed.id()));
    }

    @Test
    void theSyncTokenOverloadDeduplicatesaRetriedCommitOverHessian() {
        // The 7-arg RepositoryEndpoint overload SynchronizationController drives carries the durable per-commit
        // token as a request field, so a retry after a lost response dedups over the Hessian wire.
        VersionId base = service.share("proj", bookProject(), log).id();
        ChangePackage cp = new ChangePackage(List.of(new AttributeOperation(book, "title", null, "EMF")), log);
        CommitToken token = CommitToken.create();

        Version first = client.commit("proj", Branch.DEFAULT, base, cp, log, "alice", token);
        // Retry with the SAME token against the now-stale base → deduplicated to the original version.
        Version retry = client.commit("proj", Branch.DEFAULT, base, cp, log, "alice", token);

        assertEquals(first.id(), retry.id(), "same token → deduplicated over Hessian despite the stale base");
        assertEquals(2, service.getHistory("proj", Branch.DEFAULT).size(), "no duplicate version appended");
    }

    @Test
    void theFullOperationTaxonomyRoundTripsThroughTheHessianWire() {
        VersionId base = service.share("proj", bookProject(), log).id();

        ModelElement ada = ModelElement.create(author, "Author");
        ada.setAttribute("name", "Ada");
        ada.setAttribute("works", 7); // an Integer attribute → exercises typed values over Hessian

        List<AbstractOperation> ops = List.of(
                new AttributeOperation(book, "title", null, "EMF"),
                new CreateDeleteOperation(ada, false),
                new SingleReferenceOperation(book, "editor", null, author),
                new MultiReferenceOperation(book, "authors", true, 0, List.of(author)),
                new MReferenceMoveOperation(book, "authors", author, 0, 0),
                new CompositeOperation(List.of(
                        new AttributeOperation(book, "subtitle", null, "v1"),
                        new AttributeOperation(book, "subtitle", "v1", "v2"))));

        Version v1 = client.commit("proj", Branch.DEFAULT, base, new ChangePackage(ops, log), log, "alice");

        // The server stored and returned exactly the operations we sent, decoded to equal objects.
        assertEquals(ops, client.getChanges("proj", base, v1.id()));
    }

    @Test
    void lockRoundTripsAndAStaleCommitIsRejectedOverHessian() {
        VersionId base = service.share("proj", bookProject(), log).id();

        LockToken token = client.acquireLock("proj", "alice");
        assertEquals("proj", token.projectId());
        client.releaseLock("proj", token); // must not throw

        // A stale optimistic commit is rejected, and the exception type is reconstructed client-side.
        ChangePackage a = new ChangePackage(List.of(new AttributeOperation(book, "title", null, "A")), log);
        client.commit("proj", Branch.DEFAULT, base, a, log, "alice"); // advances the head
        ChangePackage b = new ChangePackage(List.of(new AttributeOperation(book, "title", null, "B")), log);
        assertThrows(CommitRejectedException.class,
                () -> client.commit("proj", Branch.DEFAULT, base, b, log, "alice"));
    }

    // ---- the type-allowlist guard ----------------------------------------------

    public static final class Gadget implements Serializable {
        public String command = "rm -rf /";
    }

    @Test
    void theTypeAllowlistGuardRefusesToConstructAnUnlistedClass() {
        // A hostile stream, encoded without any allowlist, names an arbitrary application class.
        byte[] hostile = HessianWire.encode(new Gadget(), new com.caucho.hessian.io.SerializerFactory());

        // Decoded through the strict guard, it degrades to a plain map — the class is never constructed.
        Object decoded = HessianWire.decode(hostile, HessianTypeAllowlist.strict().serializerFactory());
        assertFalse(decoded instanceof Gadget, "the guard must not instantiate an unlisted class");
        assertNotEquals(Gadget.class, decoded.getClass());

        // The neutral wire the transport actually uses round-trips intact under the same guard.
        java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("k", new java.util.ArrayList<>(List.of("a", 1L, Boolean.TRUE)));
        Object neutral = HessianWire.decode(
                HessianWire.encode(payload, HessianTypeAllowlist.strict().serializerFactory()),
                HessianTypeAllowlist.strict().serializerFactory());
        assertEquals(payload, neutral);
    }
}
