package com.humanfactor.emf.repository.it.example;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.emf.EmfContentTypeHandler;
import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypes;
import com.humanfactor.emf.repository.clientkit.repo.WorkspaceActions;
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
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * ADR 0014 phase 4, end to end over HTTP: {@link WorkspaceActions#ensureMetamodel} resolves a checked-out project by
 * its recorded <b>content-type</b>, dispatching through the {@link EmfContentTypeHandler} bound in {@link ContentTypes}
 * — the metamodel-neutral generalization of the ADR 0008 metamodel-id path. A client that lacks the (dynamic) metamodel
 * fetches and registers it; a client that already has it does nothing.
 */
class EnsureMetamodelContentTypeOverHttpTest {

    private static final String NS_URI = "http://vellum.test/ct-checkout/1.0";
    private static final String CONTENT_TYPE = "emf:" + NS_URI;
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");

    private RepositoryHttpServer server;
    private MetamodelRegistry registry;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();

        // The workbench's registry starts without the dynamic metamodel; the EMF handler resolves/registers through it.
        registry = new MetamodelRegistry();
        ContentTypes.bind(new EmfContentTypeHandler(registry));
    }

    @AfterEach
    void stop() {
        ContentTypes.unbind(ContentType.SCHEME_EMF);
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void ensureMetamodelResolvesByContentTypeWhenTheClientLacksTheMetamodel() {
        RepositoryHttpClient alice = login();

        // Share a project recording its content-type (ADR 0014) and publish the metamodel bytes to the catalog, exactly
        // as WorkspaceActions.shareLocal / publishMetamodel do — but here the sharer's metamodel is NOT in `registry`.
        EPackage metamodel = noteMetamodel();
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("n1"), "Note"));
        alice.share("notes", project, LOG, NS_URI, CONTENT_TYPE);
        alice.putCatalogMetamodel(NS_URI, EmfMetamodels.toEcoreBundle(metamodel));

        assertFalse(registry.isRegistered(NS_URI), "the checking-out workbench does not have the metamodel yet");

        // The phase-4 checkout hook: content-type-first resolution.
        WorkspaceActions.ensureMetamodel(alice, "notes");

        assertTrue(registry.isRegistered(NS_URI), "ensureMetamodel fetched-and-registered it via the content-type seam");
        assertNotNull(registry.resolve(NS_URI).orElseThrow().getEClassifier("Note"),
                "the fetched metamodel resolves with its structure — the project is now openable");
    }

    @Test
    void ensureMetamodelIsANoOpWhenAlreadyResolvable() {
        RepositoryHttpClient alice = login();
        EPackage metamodel = noteMetamodel();
        registry.register(metamodel); // the workbench already has it
        alice.share("notes", new InMemoryProject(), LOG, NS_URI, CONTENT_TYPE);
        // No catalog/attachment published — if ensureMetamodel tried to fetch, it would find nothing; it must not try.
        WorkspaceActions.ensureMetamodel(alice, "notes");
        assertTrue(registry.isRegistered(NS_URI), "still resolvable; nothing was fetched or lost");
    }

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login("alice", "pw");
        return client;
    }

    private static EPackage noteMetamodel() {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("ctcheckout");
        pkg.setNsPrefix("ct");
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
