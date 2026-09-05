package com.humanfactor.emf.repository.it.example;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.client.workspace.SessionAuthenticator;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.repo.ServerSession;
import com.humanfactor.emf.repository.clientkit.repo.WorkspaceActions;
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

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A project whose models are a flat graph records its content-type at share, and is therefore resolvable afterwards.
 *
 * <h2>What "metamodel-neutral" was not</h2>
 * The neutral kit learns a project's content-type from a stamp on its <b>reserved-structure model node</b>, and that
 * stamp was written in exactly two places, both inside {@code EmfModelMapper}. {@code ProjectMetamodel} described
 * itself as framework-neutral and documented the stamp as something "a {@code ModelMapper} stamps" — an obligation
 * the seam never declared and one family met.
 *
 * <p>A JSON-LD or Rubric project has no model node to stamp: the mapper synthesizes a containment root, not a Vellum
 * directory. So such a project recorded <b>neither</b> a content-type nor a metamodel id — measured, not assumed:
 * {@code ProjectMetamodel.idOf} and {@code contentTypeOf} both answer {@code null} for one. It follows that share
 * published no metamodel and checkout could resolve no binding, so the whole distribution path, and the inbound
 * binding path built on it, were inert for every family but EMF. Nothing failed. It did nothing, which is why it
 * lasted.
 *
 * <p>The content-type is now on the {@link com.humanfactor.emf.repository.clientkit.mapping.ModelMapper} seam, where
 * the compiler asks every family for it, and {@code shareLocal} takes it for a project that carries no stamp. This
 * walks that: share a flat-graph project through the real primitive, then check the server recorded what the family
 * says its models are, and that a peer can get from there back to a binding.
 */
class FlatGraphShareRecordsItsContentTypeTest {

    private static final String RUBRIC_ID = "https://example.org/metamodels/flat/1";
    private static final byte[] RUBRIC = ("""
            { "$grammar": "vellum/rubric/1", "id": "%s",
              "classes": { "Note": { "features": { "title": { "attr": "string" } } } } }""".formatted(RUBRIC_ID))
            .getBytes(UTF_8);

    private RepositoryHttpServer server;
    private RepositoryHttpClient alice;
    private ServerSession connection;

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
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void aDeclaredContentTypeIsRecordedAndCarriesTheProjectBackToItsBinding(@TempDir Path root) {
        alice.putCatalogMetamodel(RUBRIC_ID, RUBRIC);
        WorkspaceView workspace = WorkspaceView.atRoot(root);
        workspace.restore();

        // The family's own answer, not the caller's guess: the mapper says what its models are.
        JsonLdModelMapping mapper = new JsonLdModelMapping(RUBRIC_ID);
        ContentType declared = mapper.contentType();
        assertEquals("jsonld:" + RUBRIC_ID, declared.format(),
                "a JSON-LD graph described by a Rubric is a JSON-LD graph; the scheme says what to read it with");

        ProjectSpaceView node = workspace.createLocal("notes", "notes", flatGraph());
        WorkspaceActions.shareLocal(alice, connection, workspace, node, "notes", "share notes", declared);

        assertEquals(declared.format(), alice.contentTypeOf("notes"),
                "the server must record what the family declared, or a checkout has nothing to dispatch on");
        assertEquals(RUBRIC_ID, alice.metamodelOf("notes"),
                "the content-type's identifier is the metamodel id, so the two cannot disagree");

        // The point of recording it: a peer gets from the project back to the family's binding.
        MetamodelBinding<?> binding = WorkspaceActions.bindingFor(alice, "notes").orElseThrow(
                () -> new AssertionError("a project that records its metamodel must resolve back to a binding; "
                        + "without the declaration there is no id to fetch a definition by, and this is empty"));
        assertEquals(RUBRIC_ID, binding.metamodelId());
        assertTrue(binding.validator().isPresent(),
                "and it is the Rubric family's binding, which is the one that carries a validator");
    }

    /**
     * The contrast, and the state this closes: without a declaration a flat-graph project still records nothing.
     *
     * <p>Kept as a case rather than deleted, because it is what the six-argument {@code shareLocal} does and is
     * documented to do — a project that neither stamps nor declares records no content-type. That is the behaviour
     * every non-EMF family had, silently, and the reason it is worth naming is that <em>nothing about it looks like
     * a failure</em>: the share succeeds and the project is perfectly usable, right up to the moment someone needs
     * its schema.
     */
    @Test
    void withoutADeclarationAFlatGraphProjectStillRecordsNothing(@TempDir Path root) {
        alice.putCatalogMetamodel(RUBRIC_ID, RUBRIC);
        WorkspaceView workspace = WorkspaceView.atRoot(root);
        workspace.restore();

        ProjectSpaceView node = workspace.createLocal("bare", "bare", flatGraph());
        WorkspaceActions.shareLocal(alice, connection, workspace, node, "bare", "share bare");

        assertNull(alice.contentTypeOf("bare"), "nothing stamped it and nothing declared it");
        assertNull(alice.metamodelOf("bare"));
        assertFalse(WorkspaceActions.bindingFor(alice, "bare").isPresent(),
                "so there is no id to fetch a definition by, and the binding path cannot start");
    }

    /** A flat graph: nodes with no reserved-structure model node to stamp — the shape the whole case is about. */
    private static InMemoryProject flatGraph() {
        InMemoryProject project = new InMemoryProject();
        ModelElement note = ModelElement.create(ModelElementId.fromString("n1"), "Note");
        note.setAttribute("title", "Engines");
        project.addElement(note);
        return project;
    }
}
