package com.humanfactor.emf.repository.it.example;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.clientkit.repo.WorkspaceActions;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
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
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The containment join, end to end over HTTP: a published Rubric becomes the containment policy that makes a
 * conflict inbox report a double container the merge does not grade.
 *
 * <h2>The two ends and the middle</h2>
 * {@code MetamodelBinding.containmentPolicy()} knew which features own their children.
 * {@code ControllerSyncGateway.withContainment} knew what to do with a policy. Nothing connected them, so the
 * capability existed twice and was reachable nowhere — the same shape, and the same remedy, as
 * {@code RubricPreCommitGateOverHttpTest} records for the pre-commit gate. {@code WorkspaceActions.installContainment}
 * is that middle, and this drives it exactly as a consumer would:
 *
 * <ol>
 *   <li>publish the {@code rubric-json} metamodel and share a project against it;</li>
 *   <li>check out, and let {@code installContainment} do the whole resolution — read the project's recorded
 *       metamodel id, fetch the definition the server holds, rebuild the binding from bytes that carry no format
 *       tag, take its containment policy and install it;</li>
 *   <li>produce the shape no operation pair is wrong in, and read the inbox.</li>
 * </ol>
 *
 * <h2>Why move-vs-move is the shape</h2>
 * Two actors reparent one chapter into two different books. The adds land on <b>different owner elements</b>, so the
 * pairwise detector never pairs them and the merge grades <b>zero</b> decisions — nothing blocks, and the state has
 * one child with two containers. A check over the merged state is the only thing that can see it, which is why these
 * belong on the soft-warning path and why a policy has to reach that path for them to run at all.
 *
 * <p>The negative control is not decoration: the same project, the same conflict, through a gateway nobody installed
 * a policy on, must report nothing. Without it an inbox that warned indiscriminately would satisfy the assertion
 * above on its own.
 */
class RubricContainmentReachesTheInboxOverHttpTest {

    private static final String MM_ID = "https://example.org/metamodels/shelf/1";

    /** {@code chapters} is containment; {@code cites} points without owning, so only one of them is a container. */
    private static final byte[] RUBRIC = ("""
            { "$grammar": "vellum/rubric/1", "id": "%s",
              "classes": {
                "Book":    { "features": {
                  "chapters": { "ref": "Chapter", "containment": true, "many": true },
                  "cites":    { "ref": "Book", "many": true } } },
                "Chapter": { "features": { "heading": { "attr": "string" } } } } }""".formatted(MM_ID))
            .getBytes(UTF_8);

    private static final ModelElementId BOOK_A = ModelElementId.fromString("bookA");
    private static final ModelElementId BOOK_B = ModelElementId.fromString("bookB");
    private static final ModelElementId CHAPTER = ModelElementId.fromString("ch1");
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
    void aPublishedRubricBecomesTheContainmentPolicyTheInboxChecksWith() {
        ProjectSpace space = shareThenCheckOutAtRoot();
        // Our workspace moves the chapter into book A: the LOCAL side.
        reparentInto(space, BOOK_A);
        // Someone else moves the same chapter into book B and commits it: the INCOMING side. Committed AFTER the
        // checkout on purpose — a workspace that had already pulled it would apply that add twice through the merge.
        commitTheOtherReparent(space);

        ControllerSyncGateway sync = WorkspaceActions.installContainment(alice, "shelf",
                new ControllerSyncGateway(alice, space));

        ConflictInbox inbox = sync.conflicts();
        assertTrue(inbox.decisions().isEmpty(),
                "move-vs-move is ungraded — the adds are on different owners, so the detector never pairs them: "
                        + inbox.decisions());
        assertTrue(inbox.softWarnings().stream().anyMatch(w -> w.contains("is contained 2 times")),
                "the published rubric said `chapters` is containment, so the inbox must see the chapter now has two "
                        + "containers: " + inbox.softWarnings());
        space.close();
    }

    /**
     * The negative control. The same project and the same conflict, through a gateway nobody installed a policy on,
     * reports nothing — so the warning above comes from the metamodel having been resolved and not from an inbox
     * that complains either way.
     */
    @Test
    void withoutTheJoinTheSameConflictIsSilent() {
        ProjectSpace space = shareThenCheckOutAtRoot();
        reparentInto(space, BOOK_A);
        commitTheOtherReparent(space);

        ConflictInbox inbox = new ControllerSyncGateway(alice, space).conflicts();
        assertFalse(inbox.softWarnings().stream().anyMatch(w -> w.contains("is contained 2 times")),
                "with no policy installed nothing knows `chapters` is containment: " + inbox.softWarnings());
        space.close();
    }

    /** Publishes the rubric, shares against it, and checks out a workspace sitting at the root version. */
    private ProjectSpace shareThenCheckOutAtRoot() {
        alice.putCatalogMetamodel(MM_ID, RUBRIC);
        VersionId root = alice.share("shelf", seed(), LOG, MM_ID, null);
        return new ProjectSpace("shelf", alice.checkout("shelf", Branch.DEFAULT).project(), root);
    }

    /** The other actor's reparent, landed on the server so it arrives as the incoming span. */
    private void commitTheOtherReparent(ProjectSpace space) {
        alice.commit("shelf", Branch.DEFAULT, space.baseVersion(),
                new ChangePackage(List.of(owns(BOOK_B)), LOG), LOG, "alice");
    }

    /** Adds the chapter to {@code book}'s containment feature, applying and recording it — what an editor does. */
    private static void reparentInto(ProjectSpace space, ModelElementId book) {
        AbstractOperation op = owns(book);
        op.apply(space.project());
        space.record(op);
    }

    private static AbstractOperation owns(ModelElementId book) {
        return new MultiReferenceOperation(book, "chapters", true, 0, List.of(CHAPTER));
    }

    /** Two books and one chapter, contained by neither yet — so each side's reparent is legal on its own. */
    private static InMemoryProject seed() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(BOOK_A, "Book"));
        project.addElement(ModelElement.create(BOOK_B, "Book"));
        ModelElement chapter = ModelElement.create(CHAPTER, "Chapter");
        chapter.setAttribute("heading", "One");
        project.addElement(chapter);
        return project;
    }
}
