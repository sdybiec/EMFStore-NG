package com.humanfactor.emf.repository.it.example;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.client.workspace.SessionAuthenticator;
import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfContentTypeHandler;
import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypes;
import com.humanfactor.emf.repository.clientkit.repo.ServerSession;
import com.humanfactor.emf.repository.clientkit.repo.WorkspaceActions;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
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

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;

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
 * Two projects, one metamodel namespace, two revisions of it — and each project checks out against <em>its own</em>
 * schema.
 *
 * <h2>The defect this reproduces</h2>
 * The kit publishes a shared metamodel to the server-wide catalog (Option B(ii)) and attaches it per project (Option
 * B(i)) only as a fallback. A catalog namespace pointer is <b>append-only</b>, so the second project to share an
 * <em>evolved</em> metamodel under a namespace another project already published is refused — and
 * {@code WorkspaceActions.putBackingArtifact} caught that refusal in a branch written for, and named after, a server
 * with no catalog at all. It then took the fallback, which is the correct thing to do; what was not correct is that
 * {@code fetchMetamodel} read the <em>catalog</em> first. So the second project's true schema sat on the server, in
 * the attachment, while every checkout of it registered the first project's older revision instead. Share reported
 * success and the model opened against the wrong metamodel.
 *
 * <p><b>The rule is not the bug, and neither is the fallback.</b> The keys are what settle it: an attachment belongs
 * to <em>this project</em>, a catalog entry to <em>an nsURI shared by every project that uses it</em>. Only the first
 * can never be wrong here. Catalog-first was already wrong before the namespace became append-only — while the
 * pointer was last-write-wins, sharing project A then project B left the catalog at B's revision and <em>A's</em>
 * checkout silently registered it. Append-only reversed which revision you get and made it permanent, which is the
 * only reason this became reproducible enough to find.
 *
 * <h2>Why it drives the real share primitive</h2>
 * {@link WorkspaceActions#shareLocal} is the kit's share entry point, and before this test nothing in the default
 * build called it: every caller is RCP production code or an RCP {@code *LiveTest}, and those build only under the
 * {@code tycho} profile. The integration tests around it all say "exactly what {@code shareLocal} does" and then do
 * it by hand — which is precisely how a defect can live in the half nobody drives. This test asserts on the schema a
 * checkout resolves, having got there through the same call the workbench makes.
 */
class SharedNamespaceMetamodelDriftOverHttpTest {

    private static final String NS_URI = "http://vellum.test/drift/1.0";

    private RepositoryHttpServer server;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        // No catalog operators configured, so the namespace pointer is strictly append-only — a stock node.
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
    }

    @AfterEach
    void stop() {
        ContentTypes.unbind(ContentType.SCHEME_EMF);
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void eachProjectResolvesTheRevisionItWasSharedWithEvenWhenTheyShareANamespace(@TempDir Path root) {
        RepositoryHttpClient alice = login();
        WorkspaceView workspace = WorkspaceView.atRoot(root);
        workspace.restore();
        ServerSession connection = connectionFor(alice);

        // Project "first" is shared by a client holding revision 1 of the namespace. The catalog is empty, so this
        // publishes cleanly and no attachment is written.
        share(workspace, connection, alice, "first", revisionOne());

        // Project "second" is shared by a client holding revision 2 of the same namespace. The catalog refuses the
        // repoint; the kit falls back to attaching revision 2 to this project.
        share(workspace, connection, alice, "second", revisionTwo());

        assertArrayEquals(EmfMetamodels.toEcoreBundle(revisionOne()), alice.catalogMetamodel(NS_URI),
                "the catalog still holds revision 1 — append-only did its job and nothing repointed it");
        assertNull(alice.downloadMetamodel("first"),
                "the first project needed no attachment: its revision went to the catalog cleanly");
        assertNotNull(alice.downloadMetamodel("second"),
                "the second project's own revision must have reached the server somewhere — the attachment is where");

        // A fresh client, holding neither revision, checks each project out. This is the assertion that matters:
        // it is about the schema the project actually resolves, not about which store it came from.
        assertTrue(hasAuthor(resolvedFor(alice, "second")),
                "the second project must resolve the revision it was shared with (Author is revision 2's addition). "
                        + "Reading the catalog first hands back revision 1 here, and the model opens against a "
                        + "metamodel that does not describe it.");
        assertTrue(!hasAuthor(resolvedFor(alice, "first")),
                "and the first project must still resolve revision 1 — the fix must not simply invert the mistake");
    }

    /** Shares {@code projectId} through the real kit primitive, with {@code metamodel} as the sharer's schema. */
    private void share(WorkspaceView workspace, ServerSession connection, RepositoryHttpClient client,
                       String projectId, EPackage metamodel) {
        MetamodelRegistry sharer = new MetamodelRegistry();
        sharer.register(metamodel);
        ContentTypes.unbind(ContentType.SCHEME_EMF);
        ContentTypes.bind(new EmfContentTypeHandler(sharer));

        ProjectSpaceView node = workspace.createLocal(projectId, projectId, stamped());
        WorkspaceActions.shareLocal(client, connection, workspace, node, projectId, "share " + projectId);
        node.close();
    }

    /** The metamodel a client with an empty registry ends up with after checking {@code projectId} out. */
    private EPackage resolvedFor(RepositoryHttpClient client, String projectId) {
        MetamodelRegistry checkingOut = new MetamodelRegistry();
        ContentTypes.unbind(ContentType.SCHEME_EMF);
        ContentTypes.bind(new EmfContentTypeHandler(checkingOut));
        WorkspaceActions.ensureMetamodel(client, projectId);
        return checkingOut.resolve(NS_URI)
                .orElseThrow(() -> new AssertionError("nothing was registered for " + projectId));
    }

    private static boolean hasAuthor(EPackage metamodel) {
        EClass note = (EClass) metamodel.getEClassifier("Note");
        assertNotNull(note, "the registered metamodel must at least carry the Note type");
        return note.getEStructuralFeature("author") != null;
    }

    /** A one-model project stamped with the namespace, which is what makes the share flow publish a metamodel. */
    private static InMemoryProject stamped() {
        InMemoryProject project = new InMemoryProject();
        InMemoryModelElement model = new InMemoryModelElement(ModelElementId.fromString("m1"), "Note");
        model.setAttribute(Structure.METAMODEL_NS_URI, NS_URI);
        project.addElement(model);
        return project;
    }

    private static EPackage revisionOne() {
        return note(false);
    }

    /** Revision 2 adds {@code author} — the same namespace, evolved, which is the whole situation. */
    private static EPackage revisionTwo() {
        return note(true);
    }

    private static EPackage note(boolean withAuthor) {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("drift");
        pkg.setNsPrefix("drift");
        pkg.setNsURI(NS_URI);
        EClass note = EcoreFactory.eINSTANCE.createEClass();
        note.setName("Note");
        note.getEStructuralFeatures().add(attribute("title"));
        if (withAuthor) {
            note.getEStructuralFeatures().add(attribute("author"));
        }
        pkg.getEClassifiers().add(note);
        return pkg;
    }

    private static EAttribute attribute(String name) {
        EAttribute attribute = EcoreFactory.eINSTANCE.createEAttribute();
        attribute.setName(name);
        attribute.setEType(EcorePackage.Literals.ESTRING);
        return attribute;
    }

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login("alice", "pw");
        return client;
    }

    /** A ServerSession carrying the same session id as {@code client}, so the share records the right author. */
    private ServerSession connectionFor(RepositoryHttpClient client) {
        String sid = client.login("alice", "pw");
        ServerSession connection = new ServerSession(
                new ServerInfo("srv", "localhost", server.port(), Protocol.HTTPS, null));
        SessionAuthenticator auth = credentials -> new SessionId(sid);
        connection.login(new Credentials("alice", "pw"), auth);
        return connection;
    }
}
