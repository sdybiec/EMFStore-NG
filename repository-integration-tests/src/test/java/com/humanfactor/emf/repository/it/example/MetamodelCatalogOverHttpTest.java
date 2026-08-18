package com.humanfactor.emf.repository.it.example;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.repo.HttpRepositoryGateway;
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
import java.util.List;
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
 * The server-wide, content-addressed metamodel catalog (Option B(ii); metamodel distribution): a metamodel is published
 * to the server keyed by nsURI and <b>content-addressed by hash</b>, so identical {@code .ecore} bytes are stored once
 * however many projects share the metamodel — the de-duplication B(i) (per-project attachment) lacks. The server stores
 * the bytes <b>opaquely</b> (never parsed), so the metamodel-agnostic invariant (ADR 0004/0008) holds; the catalog is
 * <b>server-wide</b>, not project-scoped, so any authenticated user may read it.
 */
class MetamodelCatalogOverHttpTest {

    private static final String NS_URI = "http://vellum.test/catalog/1.0";
    private static final String NS_URI_ALIAS = "http://vellum.test/catalog/alias";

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
    void identicalMetamodelsAreContentAddressedAndStoredOnce() {
        RepositoryHttpClient alice = login("alice");
        byte[] ecore = EmfMetamodels.toEcoreBundle(noteMetamodel());

        String hash = alice.putCatalogMetamodel(NS_URI, ecore);
        assertNotNull(hash);
        assertEquals(64, hash.length(), "the content hash is a SHA-256 hex digest");

        // Re-publishing the same nsURI + bytes (as a second project sharing the metamodel would) is idempotent — same
        // content hash, no new blob.
        assertEquals(hash, alice.putCatalogMetamodel(NS_URI, ecore), "re-publishing the same metamodel dedupes");

        // Publishing the *same bytes* under a different nsURI resolves to the *same content hash* — the blob is stored
        // once and shared, which is what content-addressing gives you.
        assertEquals(hash, alice.putCatalogMetamodel(NS_URI_ALIAS, ecore), "identical bytes are content-addressed alike");
        assertEquals(hash, alice.catalogMetamodelHash(NS_URI));
        assertEquals(hash, alice.catalogMetamodelHash(NS_URI_ALIAS));

        assertTrue(alice.catalogNsUris().containsAll(List.of(NS_URI, NS_URI_ALIAS)));
        assertNull(alice.catalogMetamodel("http://vellum.test/absent"), "an unpublished nsURI has no content");
        assertNull(alice.catalogMetamodelHash("http://vellum.test/absent"));
    }

    @Test
    void aClientFetchesAMetamodelFromTheCatalogByNsUriAndRegistersIt() {
        RepositoryHttpClient alice = login("alice");
        byte[] ecore = EmfMetamodels.toEcoreBundle(noteMetamodel());
        alice.putCatalogMetamodel(NS_URI, ecore);

        // The server serves the opaque bytes back verbatim, and a fresh client-side registry gains the metamodel.
        byte[] fetched = alice.catalogMetamodel(NS_URI);
        assertArrayEquals(ecore, fetched, "the server serves the catalog bytes verbatim (never parsed)");
        MetamodelRegistry registry = new MetamodelRegistry();
        assertFalse(registry.isRegistered(NS_URI));
        EmfMetamodels.registerInto(registry, Map.of(NS_URI, fetched));
        assertNotNull(registry.resolve(NS_URI).orElseThrow().getEClassifier("Note"),
                "the fetched catalog metamodel resolves with its structure");
    }

    @Test
    void theCatalogIsServerWideNotProjectScoped() {
        // Alice publishes; bob — a different authenticated user with no project role — can still read it. (Contrast
        // B(i), which is READ-gated on a specific project.)
        byte[] ecore = EmfMetamodels.toEcoreBundle(noteMetamodel());
        login("alice").putCatalogMetamodel(NS_URI, ecore);

        RepositoryHttpClient bob = login("bob");
        assertArrayEquals(ecore, bob.catalogMetamodel(NS_URI), "any authenticated user reads the server-wide catalog");

        // And the kit gateway binding round-trips the same way (it delegates to the client's session).
        HttpRepositoryGateway gateway = new HttpRepositoryGateway(bob);
        assertArrayEquals(ecore, gateway.fetchCatalogMetamodel(null, NS_URI), "the gateway fetches from the catalog");
        String hash = gateway.publishMetamodel(null, NS_URI_ALIAS, ecore);
        assertEquals(64, hash.length(), "the gateway publishes to the catalog");
    }

    private RepositoryHttpClient login(String user) {
        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login(user, "pw");
        return client;
    }

    /** A minimal dynamic metamodel — a {@code Note} with a {@code title}. */
    private static EPackage noteMetamodel() {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("catalog");
        pkg.setNsPrefix("cat");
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
