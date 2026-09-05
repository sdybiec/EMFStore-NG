package com.humanfactor.emf.repository.it.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.client.workspace.SessionAuthenticator;
import com.humanfactor.emf.repository.clientkit.emf.HistoryPortability;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelManager;
import com.humanfactor.emf.repository.clientkit.repo.HttpRepositoryGateway;
import com.humanfactor.emf.repository.clientkit.repo.ServerSession;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Instant;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The headless Export/Import History core (B(iii)), driven against a real server.
 *
 * <h2>Why this test did not exist</h2>
 * {@link HistoryPortability} was <b>promoted out of the RCP</b> into the kit, and its own javadoc gives the reason:
 * "a caller owns only the file/dialog interaction, so the whole wiring is exercised without a native
 * {@code FileDialog}". The class moved and its tests did not. Its only coverage was
 * {@code HistoryHandlersEndToEndLiveTest} and {@code HistoryCommandServiceLiveTest} in
 * {@code com.vellum.workbench.tests}, and {@code repository-rcp} declares no modules outside the {@code tycho}
 * profile — which needs a pinned Eclipse target platform and is invoked deliberately. So the default build compiled
 * this class and ran none of it.
 *
 * <p>What <em>was</em> tested is the part that was already easy: {@code PortableHistoryBundleTest} covers the bundle
 * format. The composition around it — resolve the project's metamodel, decide whether the export can be
 * self-contained, register a bundled metamodel <em>before</em> the history reaches the server, persist it so it
 * survives a restart — is the part with the decisions in it, and none of it ran.
 *
 * <p>Driven over HTTP rather than against fakes because {@code exportBytes} takes a concrete
 * {@code RepositoryHttpClient} to read the project's recorded metamodel id: a stub would be a different composition.
 */
class HistoryPortabilityOverHttpTest {

    private static final String NS_URI = "http://vellum.test/portable/1.0";
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");

    private RepositoryHttpServer server;
    private RepositoryHttpClient alice;
    private ServerSession connection;
    private HttpRepositoryGateway gateway;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();

        alice = new RepositoryHttpClient(
                URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        String sid = alice.login("alice", "pw");
        connection = new ServerSession(new ServerInfo("srv", "localhost", server.port(), Protocol.HTTPS, null));
        connection.login(new Credentials("alice", "pw"), credentials -> new SessionId(sid));
        gateway = new HttpRepositoryGateway(alice);
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    /**
     * The whole point of a portable bundle: a project exported by a client that has the metamodel is importable by one
     * that does not, and the importing client is left able to open it.
     */
    @Test
    void aSelfContainedExportCarriesItsMetamodelToAClientThatLacksIt(@TempDir Path exporterStore,
                                                                     @TempDir Path importerStore) {
        MetamodelManager exporter = new MetamodelManager(exporterStore);
        exporter.registry().register(noteMetamodel());
        VersionId head = alice.share("notes", model(), LOG, NS_URI, null);

        byte[] file = HistoryPortability.exportBytes(connection, gateway, alice, exporter, "notes");
        assertTrue(HistoryPortability.isSelfContained(file),
                "the exporter can resolve the project's metamodel, so the export must bundle it");

        // A different client: empty registry, its own store. This is the machine the file is carried to.
        MetamodelManager importer = new MetamodelManager(importerStore);
        assertFalse(importer.registry().isRegistered(NS_URI), "the importing client does not have the metamodel");

        HistoryPortability.Imported imported =
                HistoryPortability.importBytes(connection, gateway, importer, "notes-copy", file);

        assertTrue(imported.registeredMetamodels().contains(NS_URI),
                "the bundled metamodel must be registered, and reported as registered: " + imported);
        assertNotNull(importer.registry().resolve(NS_URI).orElseThrow().getEClassifier("Note"),
                "...and resolve with its structure, or the imported project cannot be opened");
        assertEquals(head, alice.headOf("notes-copy", Branch.DEFAULT),
                "the history itself must land, at the head it was exported from");
    }

    /** The registration happens before the history is sent, and outlives the session that did it. */
    @Test
    void anImportedMetamodelSurvivesARestartOfTheImportingClient(@TempDir Path exporterStore,
                                                                 @TempDir Path importerStore) {
        MetamodelManager exporter = new MetamodelManager(exporterStore);
        exporter.registry().register(noteMetamodel());
        alice.share("notes", model(), LOG, NS_URI, null);
        byte[] file = HistoryPortability.exportBytes(connection, gateway, alice, exporter, "notes");

        MetamodelManager importer = new MetamodelManager(importerStore);
        HistoryPortability.importBytes(connection, gateway, importer, "notes-copy", file);

        // "Restart": a fresh manager over the same store directory, as a next launch builds.
        MetamodelManager relaunched = new MetamodelManager(importerStore);
        assertFalse(relaunched.registry().isRegistered(NS_URI), "a fresh registry starts empty, before the reload");
        assertFalse(relaunched.store().reload(relaunched.registry()).isEmpty(),
                "the import's best-effort persistence must have written something to reload. It registers through a "
                        + "temp file it then deletes, so what the store records has to be its own copy, not that "
                        + "temp path — otherwise this survives exactly until the process exits.");
        assertTrue(relaunched.registry().isRegistered(NS_URI),
                "...and the reload must bring back the metamodel the import registered");
    }

    /**
     * The other branch, which is the one that decides whether a bundle is even attempted: an exporter that cannot
     * resolve the project's metamodel writes a plain history, and importing it registers nothing. The target must
     * then already have the metamodel — a documented, worse outcome, and the reason the first case matters.
     */
    @Test
    void anExporterWithoutTheMetamodelWritesAPlainHistoryThatStillImports(@TempDir Path store,
                                                                          @TempDir Path importerStore) {
        MetamodelManager cannotResolve = new MetamodelManager(store); // empty registry
        VersionId head = alice.share("notes", model(), LOG, NS_URI, null);

        byte[] file = HistoryPortability.exportBytes(connection, gateway, alice, cannotResolve, "notes");
        assertFalse(HistoryPortability.isSelfContained(file),
                "nothing to bundle, so this must be a plain history rather than an empty bundle");

        MetamodelManager importer = new MetamodelManager(importerStore);
        HistoryPortability.Imported imported =
                HistoryPortability.importBytes(connection, gateway, importer, "notes-copy", file);

        assertTrue(imported.registeredMetamodels().isEmpty(), "a plain history carries no metamodel to register");
        assertEquals(head, alice.headOf("notes-copy", Branch.DEFAULT),
                "the history still lands — the project is importable, just not openable without the schema");
    }

    private static InMemoryProject model() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("n1"), "Note"));
        return project;
    }

    private static EPackage noteMetamodel() {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("portable");
        pkg.setNsPrefix("portable");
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
