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

import java.net.URI;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient;
import com.humanfactor.emf.repository.transport.hessian.server.HessianRpcServer;

/**
 * End-to-end round trip over the <em>RPC</em> Hessian transport (spec §3.2): a {@link HessianRpcClient}
 * (a {@link HessianProxyFactory}-backed {@code RepositoryEndpoint} proxy) drives a
 * {@link HessianRpcServer} ({@code HessianSkeleton} over the JDK server) across real sockets, with the
 * <em>raw domain graph</em> marshaled by {@link HessianDomainSerializerFactory}. This is the
 * interface-dispatch alternative to the neutral-map {@link HessianTransportTest}, and it proves the
 * custom record/{@link Instant}/immutable-collection serializers carry the full taxonomy — records,
 * nested composites, typed values, and shared references — over the wire.
 */
class HessianRpcTransportTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");
    private final LogMessage log = new LogMessage("system", Instant.ofEpochSecond(1700, 42), "seed");

    private RepositoryService service;
    private HessianRpcServer server;
    private HessianRpcClient client;

    @BeforeEach
    void setUp() {
        service = new RepositoryService(new InMemoryPersistenceProvider());
        server = new HessianRpcServer(service, 0).start();
        client = new HessianRpcClient(URI.create("http://localhost:" + server.port() + "/"));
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
    void commitHeadOfAndGetChangesRoundTripAsRawDomainObjects() {
        VersionId base = service.share("proj", bookProject(), log).id();
        assertEquals(base, client.headOf("proj", Branch.DEFAULT)); // VersionId record over the wire

        ChangePackage cp = new ChangePackage(List.of(new AttributeOperation(book, "title", null, "EMF")), log);
        Version committed = client.commit("proj", Branch.DEFAULT, base, cp, log, "alice"); // returns a Version graph

        assertEquals(1, committed.sequence());
        assertEquals(committed.id(), client.headOf("proj", Branch.DEFAULT));
        assertEquals(cp.operations(), client.getChanges("proj", base, committed.id()));
    }

    @Test
    void theFullTaxonomyTravelsAsRawDomainObjects() {
        VersionId base = service.share("proj", bookProject(), log).id();

        ModelElement ada = ModelElement.create(author, "Author");
        ada.setAttribute("name", "Ada");
        ada.setAttribute("works", 7); // Integer attribute → typed value through the record/graph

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

        // The raw operation graph (with shared ModelElementIds) survived the Hessian domain serializers.
        assertEquals(ops, client.getChanges("proj", base, v1.id()));
    }

    @Test
    void lockTokenRecordRoundTripsAndAStaleCommitFaultPropagates() {
        VersionId base = service.share("proj", bookProject(), log).id();

        LockToken token = client.acquireLock("proj", "alice"); // a record returned over RPC
        assertEquals("proj", token.projectId());
        client.releaseLock("proj", token); // the same record shipped back as an argument

        // A stale optimistic commit throws server-side; the Hessian fault re-throws as the domain type.
        ChangePackage a = new ChangePackage(List.of(new AttributeOperation(book, "title", null, "A")), log);
        client.commit("proj", Branch.DEFAULT, base, a, log, "alice"); // advances head
        ChangePackage b = new ChangePackage(List.of(new AttributeOperation(book, "title", null, "B")), log);
        assertThrows(CommitRejectedException.class,
                () -> client.commit("proj", Branch.DEFAULT, base, b, log, "alice"));
    }

    // ---- the type-allowlist guard (RPC mode: allow the domain, deny the rest) ---

    @Test
    void theGuardAllowsDomainTypesButRefusesToConstructAnythingElse() {
        var guarded = HessianDomainSerializerFactory.serializerFactory();

        // A repository record round-trips (the domain package is on the allowlist).
        Object domain = HessianWire.decode(HessianWire.encode(VersionId.of("v7"), guarded), guarded);
        assertEquals(VersionId.of("v7"), domain);

        // A class outside the allowed packages is never constructed — it degrades to a map rather
        // than being instantiated from the untrusted stream.
        byte[] hostile = HessianWire.encode(new probe.OutsideDomainType(), new com.caucho.hessian.io.SerializerFactory());
        Object decoded = HessianWire.decode(hostile, HessianDomainSerializerFactory.serializerFactory());
        org.junit.jupiter.api.Assertions.assertFalse(decoded instanceof probe.OutsideDomainType,
                "the guard must not instantiate a class outside the allowed packages");
    }
}
