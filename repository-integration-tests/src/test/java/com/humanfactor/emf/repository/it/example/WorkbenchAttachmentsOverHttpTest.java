package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.BlobRef;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.blob.InMemoryBlobStore;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.clientkit.files.Attachment;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.humanfactor.emf.repository.clientkit.files.BlobUnavailableException;
import com.humanfactor.emf.repository.clientkit.files.HttpBlobTransport;
import com.humanfactor.emf.repository.clientkit.files.ProjectSpaceFileNodeStore;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end M9 file attachments over a real HTTP server, driving the workbench {@link BlobService} through its
 * production bindings ({@link ProjectSpaceFileNodeStore} + {@link HttpBlobTransport}). Covers the drill-down
 * ({@code vellum-rcp-file-attachments.md} §11) round-trip: client A attaches a file, uploads it at commit time, and
 * client B checks the project out and Opens it to identical bytes — with the reference versioned by the ordinary
 * commit path and the content lazily fetched. Also covers content-address dedup and a clean missing-blob error.
 */
class WorkbenchAttachmentsOverHttpTest {

    private static final ModelElementId ROOT_MODEL = ModelElementId.fromString("thing");
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "attach");

    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withBlobStore(new InMemoryBlobStore()).start();
        baseUri = URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login("alice", "pw");
        return client;
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static InMemoryProject seedProject() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ROOT_MODEL, "Thing"));
        return project;
    }

    @Test
    void attachCommitCheckoutOpenRoundTripsIdenticalBytes() {
        RepositoryHttpClient a = login();
        a.share("P", seedProject(), LOG);

        // A attaches a file: the bytes are hashed + cached locally, a File node is recorded, nothing uploaded yet.
        CheckoutResult coA = a.checkout("P", Branch.DEFAULT);
        ProjectSpace aSpace = new ProjectSpace("P", coA.project(), coA.version());
        BlobService aFiles = new BlobService(new ProjectSpaceFileNodeStore(aSpace), new HttpBlobTransport(a));
        byte[] logo = bytes("PNG… pretend image bytes …");
        Attachment attached = aFiles.attach("/", "logo.png", logo, "image/png");

        assertTrue(aFiles.isPendingUpload(attached), "content is cache-only until commit");
        assertEquals(1, aFiles.pendingUploadCount());

        // Commit: upload the pending blob, then commit the structure change that references it.
        assertEquals(1, aFiles.uploadPending(), "the one cache-only blob is pushed");
        assertFalse(aFiles.isPendingUpload(attached), "no longer pending once uploaded");
        assertTrue(new ControllerSyncGateway(a, aSpace).commit(LOG).isCommitted());

        // B checks the project out: it brings the File node (reference), not the bytes.
        RepositoryHttpClient b = login();
        CheckoutResult coB = b.checkout("P", Branch.DEFAULT);
        ProjectSpace bSpace = new ProjectSpace("P", coB.project(), coB.version());
        BlobService bFiles = new BlobService(new ProjectSpaceFileNodeStore(bSpace), new HttpBlobTransport(b));

        List<Attachment> listed = bFiles.list("/");
        assertEquals(1, listed.size(), "the attachment checked out with the project");
        Attachment onB = listed.get(0);
        assertEquals("logo.png", onB.name());
        assertEquals(attached.blobHash(), onB.blobHash(), "same content-addressed reference");
        assertEquals(logo.length, onB.size());
        assertFalse(bFiles.isPendingUpload(onB), "a checked-out attachment is not a local pending upload (lazy)");

        // Open fetches the bytes on demand — identical to what A attached.
        assertArrayEquals(logo, bFiles.open(onB), "Open downloads the exact bytes");
        aSpace.close();
        bSpace.close();
    }

    @Test
    void reAttachingIdenticalBytesUploadsNothingAndTheServerDedups() {
        RepositoryHttpClient a = login();
        a.share("P", seedProject(), LOG);
        CheckoutResult co = a.checkout("P", Branch.DEFAULT);
        ProjectSpace space = new ProjectSpace("P", co.project(), co.version());
        BlobService files = new BlobService(new ProjectSpaceFileNodeStore(space), new HttpBlobTransport(a));

        byte[] content = bytes("the same bytes, twice");
        files.attach("/", "a.bin", content, "application/octet-stream");
        files.attach("/", "b.bin", content, "application/octet-stream"); // identical → same content hash

        assertEquals(1, files.pendingUploadCount(), "two files, one distinct blob");
        assertEquals(1, files.uploadPending(), "the shared blob is uploaded once (dedup)");

        // The store is content-addressed: uploading identical bytes again returns the same reference, stores once.
        BlobRef first = a.putBlob(content);
        BlobRef second = a.putBlob(content);
        assertEquals(first, second, "identical content → identical BlobRef (server-side dedup)");
        assertEquals(BlobService.sha256(content), first.hash(), "the reference is the client-computed content hash");
        space.close();
    }

    @Test
    void openRaisesBlobUnavailableWhenTheServerHasNoSuchBlob() {
        RepositoryHttpClient a = login();
        a.share("P", seedProject(), LOG);
        CheckoutResult co = a.checkout("P", Branch.DEFAULT);
        ProjectSpace space = new ProjectSpace("P", co.project(), co.version());
        BlobService files = new BlobService(new ProjectSpaceFileNodeStore(space), new HttpBlobTransport(a));

        // A dangling reference: a File node whose bytes were never uploaded and are not in this client's cache.
        Attachment ghost = new Attachment(ModelElementId.create(), "missing.dat", "/missing.dat",
                "0000000000000000000000000000000000000000000000000000000000000000", 4, "application/octet-stream");

        BlobUnavailableException ex = assertThrows(BlobUnavailableException.class, () -> files.open(ghost));
        assertEquals(ghost.blobHash(), ex.hash());
        space.close();
    }
}
