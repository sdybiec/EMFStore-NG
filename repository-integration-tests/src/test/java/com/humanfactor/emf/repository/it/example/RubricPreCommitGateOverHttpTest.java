package com.humanfactor.emf.repository.it.example;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.repo.WorkspaceActions;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.validate.ModelValidator;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * ADR 0013's client half, end to end: a metamodel published to the server comes back as the gate that refuses a
 * non-conformant commit before it is sent.
 *
 * <h2>The chain this exists to hold together</h2>
 * Every link was present and the chain was not. {@code MetamodelBinding.validator()} produced a
 * {@link ModelValidator}; {@code SynchronizationController.withPreCommitValidator} consumed one, its javadoc saying a
 * binding supplied it; and <b>no line in the tree went from one to the other</b> — no helper on
 * {@link MetamodelBindings} to ask a binding for its validator, and no route through the kit's own
 * {@link ControllerSyncGateway} to install one. Not in production, not in a sample, not in a test. The two ends were
 * built, documented as connected, and never joined.
 *
 * <p>So this walks the whole thing with the shipped Rubric family and a real server:
 *
 * <ol>
 *   <li>publish the {@code rubric-json} metamodel to the server (Option B(ii)) and share a project against it;</li>
 *   <li>ask {@code WorkspaceActions.bindingFor} for the project's binding — it fetches the definition the server
 *       holds and rebuilds the binding from bytes that carry <b>no format tag</b>, resolving the family through
 *       {@code ServiceLoader} (no compile-time mention of the Rubric classes here);</li>
 *   <li>take its validator and install it on the kit's production {@link ControllerSyncGateway};</li>
 *   <li>watch a commit that breaks the schema be refused <em>locally</em>, with the violations attached and the
 *       pending operations kept — then watch the repaired one land.</li>
 * </ol>
 *
 * <p>The last step is the positive control and is not decoration: a gate that refused everything would satisfy the
 * refusal on its own, and a chain that silently resolved no validator would leave commits ungated and pass every
 * assertion about the commit that succeeds.
 */
class RubricPreCommitGateOverHttpTest {

    private static final String MM_ID = "https://example.org/metamodels/gate/1";

    /** {@code title} is required — the one rule this test needs, and the reason a blank-title commit is refused. */
    private static final byte[] RUBRIC = ("""
            { "$grammar": "vellum/rubric/1", "id": "%s",
              "classes": {
                "Book": { "features": {
                  "title": { "attr": "string", "required": true },
                  "blurb": { "attr": "string" } } } } }""".formatted(MM_ID)).getBytes(UTF_8);

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "seed");

    private RepositoryHttpServer server;
    private RepositoryHttpClient alice;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
        alice = new RepositoryHttpClient(
                URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        alice.login("alice", "pw");
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void aPublishedRubricBecomesTheGateThatRefusesANonConformantCommit() {
        alice.putCatalogMetamodel(MM_ID, RUBRIC);
        VersionId root = alice.share("books", conformingSeed(), LOG, MM_ID, null);

        ProjectSpace space = new ProjectSpace("books", alice.checkout("books", Branch.DEFAULT).project(), root);
        ControllerSyncGateway sync = new ControllerSyncGateway(alice, space)
                .withPreCommitValidator(gateFor("books"));

        // Break the schema: clear the required title, applying the edit to the working copy and recording it — the
        // two halves any editor performs, and the two the gate reads (it validates the project, not the pending list).
        edit(space, null);

        CommitResult refused = sync.commit(new LogMessage("alice", Instant.ofEpochSecond(1_800), "blank the title"));
        assertEquals(CommitResult.Status.INVALID, refused.status(),
                "a workspace that breaks the metamodel's required-ness must be refused before it is sent");
        assertFalse(refused.violations().isEmpty(), "the refusal must carry what failed, or the author cannot fix it");
        // The rubric's `"required": true` is a lower bound, and the validator reports it as one — so the code is
        // `multiplicity` rather than anything named after the keyword. Asserted as observed, not as guessed.
        assertEquals(List.of("multiplicity"), refused.violations().stream().map(Violation::code).toList(),
                "the refusal must name the rule that was broken: " + refused.violations());
        assertTrue(refused.violations().get(0).toString().contains("title"),
                "...and the feature it was broken on: " + refused.violations());
        assertEquals(root, alice.headOf("books", Branch.DEFAULT),
                "nothing reached the server — the gate is local, which is what makes rejecting safe");
        assertTrue(space.hasPendingOperations(),
                "the pending edit must be kept, or the gate loses the author's work instead of protecting it");

        // The positive control: repair the model and the very same gate lets the commit through.
        edit(space, "Engines, revised");
        CommitResult landed = sync.commit(new LogMessage("alice", Instant.ofEpochSecond(1_900), "restore the title"));
        assertEquals(CommitResult.Status.COMMITTED, landed.status(),
                "a conforming workspace must still commit — a gate that refuses everything proves nothing above");
        assertEquals(landed.newVersion(), alice.headOf("books", Branch.DEFAULT));
        space.close();
    }

    /**
     * The inbound path, end to end and with nothing hand-assembled: {@code bindingFor} reads the project's recorded
     * metamodel id, fetches the definition the server holds, and rebuilds the binding from bytes that carry no
     * format tag — the direction that did not exist.
     *
     * <p>The first cut of this test built the {@code MetamodelArtifact} here, tagging the bytes {@code rubric-json}
     * by hand. That proved the validator seam and quietly assumed away the hard part, since a peer downloading a
     * definition has no format to tag it with. Doing it through the production entry point is the difference
     * between testing the join and testing the path.
     */
    private ModelValidator gateFor(String projectId) {
        Optional<MetamodelBinding<?>> binding = WorkspaceActions.bindingFor(alice, projectId);
        assertTrue(binding.isPresent(),
                "the published rubric-json definition must rebuild into a binding from its bytes alone; the server "
                        + "carries no format tag, so this is the whole inbound question");
        assertEquals(MM_ID, binding.orElseThrow().metamodelId());
        Optional<ModelValidator> validator = binding.orElseThrow().validator();
        assertTrue(validator.isPresent(),
                "the rubric binding must contribute a validator; without this the gate below would be absent and "
                        + "every assertion about a refusal would pass vacuously");
        return validator.orElseThrow();
    }

    /** Sets the Book's title to {@code title}, applying the change and recording it — what an editor does. */
    private static void edit(ProjectSpace space, String title) {
        ModelElementId book = ModelElementId.fromString("b1");
        AttributeOperation op = new AttributeOperation(
                book, "title", space.project().element(book).getAttribute("title"), title);
        op.apply(space.project());
        space.record(op);
    }

    /** One Book that satisfies the rubric, so the project starts conformant and only the edit under test breaks it. */
    private static InMemoryProject conformingSeed() {
        InMemoryProject project = new InMemoryProject();
        ModelElement book = ModelElement.create(ModelElementId.fromString("b1"), "Book");
        book.setAttribute("title", "Engines");
        project.addElement(book);
        return project;
    }
}
