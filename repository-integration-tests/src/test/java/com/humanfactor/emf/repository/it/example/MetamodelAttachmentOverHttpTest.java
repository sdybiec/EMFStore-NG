package com.humanfactor.emf.repository.it.example;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.Map;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Per-project metamodel attachment over the wire (Option B(i); metamodel distribution): a project's {@code .ecore} is
 * uploaded at share and fetched-and-dynamically-registered by a client that <b>lacks the metamodel</b>. The server
 * stores the bytes <b>opaquely</b> — it never parses them (ADR 0004/0008 metamodel-agnostic invariant) — so this is the
 * client, transport, and security wiring that lets a checkout resolve an unknown metamodel. Upload is ADMINISTER-gated,
 * download READ-gated.
 */
class MetamodelAttachmentOverHttpTest {

    private static final String NS_URI = "http://vellum.test/attachment/1.0";
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");

    private RepositoryHttpServer server;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void aClientThatLacksTheMetamodelFetchesAndRegistersItFromTheServer() {
        RepositoryHttpClient alice = login("alice");

        // Alice shares a project whose metamodel is a dynamic EPackage absent from the global registry, and uploads
        // its .ecore content so a client without the metamodel can obtain it.
        EPackage metamodel = noteMetamodel();
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("n1"), "Note"));
        alice.share("notes", project, LOG, NS_URI);
        byte[] uploaded = EmfMetamodels.toEcoreBundle(metamodel);
        alice.uploadMetamodel("notes", uploaded);

        // The server returns the exact bytes it stored — it never parsed them.
        byte[] downloaded = alice.downloadMetamodel("notes");
        assertNotNull(downloaded, "the metamodel content is available for download");
        assertArrayEquals(uploaded, downloaded, "the server serves back the opaque bytes verbatim");

        // A fresh client-side registry cannot resolve the metamodel — until it registers the downloaded content.
        MetamodelRegistry registry = new MetamodelRegistry();
        assertFalse(registry.isRegistered(NS_URI), "the importing client does not have the metamodel yet");
        EmfMetamodels.registerInto(registry, Map.of(NS_URI, downloaded));
        assertTrue(registry.isRegistered(NS_URI), "registering the fetched content resolves the metamodel");
        assertNotNull(registry.resolve(NS_URI).orElseThrow().getEClassifier("Note"),
                "the fetched metamodel resolves with its structure — the project is now openable");
    }

    @Test
    void aProjectWithoutAnUploadedMetamodelReportsNoContent() {
        RepositoryHttpClient alice = login("alice");
        alice.share("plain", new InMemoryProject(), LOG, NS_URI);
        assertNull(alice.downloadMetamodel("plain"), "no content was uploaded, so none is served");
    }

    @Test
    void downloadIsReadGatedAndUploadIsAdminGated() {
        RepositoryHttpClient alice = login("alice");
        alice.share("notes", new InMemoryProject(), LOG, NS_URI);
        alice.uploadMetamodel("notes", EmfMetamodels.toEcoreBundle(noteMetamodel()));

        // Bob authenticates but has no role on the project — both fetching and uploading are refused.
        RepositoryHttpClient bob = login("bob");
        assertThrows(Exception.class, () -> bob.downloadMetamodel("notes"), "download requires READ");
        assertThrows(Exception.class, () -> bob.uploadMetamodel("notes", new byte[] {1, 2, 3}), "upload requires ADMINISTER");
    }

    private RepositoryHttpClient login(String user) {
        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login(user, "pw");
        return client;
    }

    /** A minimal dynamic metamodel — a {@code Note} with a {@code title} — absent from the global registry. */
    private static EPackage noteMetamodel() {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("attachment");
        pkg.setNsPrefix("att");
        pkg.setNsURI(NS_URI);
        EClass note = EcoreFactory.eINSTANCE.createEClass();
        note.setName("Note");
        EAttribute title = EcoreFactory.eINSTANCE.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        note.getEStructuralFeatures().add(title);
        pkg.getEClassifiers().add(note);
        return pkg;
    }
}
