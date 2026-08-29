package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.transport.VersionSummary;

import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Branch creation and cross-branch merge <b>over HTTP</b> (spec §6) — the Java tour's scene 13, which until now could
 * only be told in-process because neither operation had a route.
 *
 * <p>The property that matters, and the reason a merge is not just a commit: the version it appends carries a
 * <b>second parent</b>. Without that the model state would still be right and the version graph would be wrong —
 * history would show the branch's work appearing on trunk from nowhere, and every downstream reader of
 * {@code mergedFrom} (the workbench's history graph, {@code HistoryModel}'s lane layout) would draw a lie. So the
 * assertions here are on the graph, not only on the state.
 */
class BranchAndMergeHttpTest {

    private static final String PROJECT = "branch-library";
    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "edit");

    private SSLContext tls;
    private RepositoryHttpServer server;
    private RepositoryHttpClient client;
    private RepositoryService service;

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        service = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured =
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0, tls).start();
        client = RepositoryHttpClient.https(URI.create("https://localhost:" + server.port()), tls);
        client.login("alice", "pw");
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private InMemoryProject seed() {
        InMemoryProject p = new InMemoryProject();
        ModelElement e = ModelElement.create(book, "Book");
        e.setAttribute("title", "Foundation");
        p.addElement(e);
        return p;
    }

    private ChangePackage retitle(String from, String to) {
        return new ChangePackage(List.<AbstractOperation>of(new AttributeOperation(book, "title", from, to)), log);
    }

    @Test
    void createsABranchAtAForkPointAndListsIt() {
        VersionId fork = client.share(PROJECT, seed(), log);

        Branch created = client.createBranch(PROJECT, "second-edition", fork);

        assertEquals("second-edition", created.name());
        assertEquals(fork, created.head()); // a new branch starts *at* the fork point, carrying no commits of its own
        assertTrue(client.branches(PROJECT).containsAll(List.of(Branch.DEFAULT, "second-edition")));
    }

    @Test
    void refusesADuplicateBranchName() {
        VersionId fork = client.share(PROJECT, seed(), log);
        client.createBranch(PROJECT, "second-edition", fork);

        // Silently aliasing an existing branch would let two clients believe they were on separate lines of history.
        assertThrows(RuntimeException.class, () -> client.createBranch(PROJECT, "second-edition", fork));
    }

    @Test
    void defaultsTheForkPointToTheCurrentHead() {
        client.share(PROJECT, seed(), log);
        VersionId head = client.commit(PROJECT, Branch.DEFAULT, client.headOf(PROJECT, Branch.DEFAULT),
                retitle("Foundation", "Foundation (2nd)"), log);

        Branch created = client.createBranch(PROJECT, "from-head", null);

        assertEquals(head, created.head());
    }

    @Test
    void aMergeCommitCarriesTheSecondParentIntoTheVersionGraph() {
        VersionId fork = client.share(PROJECT, seed(), log);
        client.createBranch(PROJECT, "second-edition", fork);

        // Diverge: trunk retitles, the branch subtitles. Two branches, two independent lines from one fork.
        VersionId trunkHead = client.commit(PROJECT, Branch.DEFAULT, fork,
                retitle("Foundation", "Foundation (trunk ed.)"), log);
        VersionId branchHead = client.commit(PROJECT, "second-edition", fork,
                new ChangePackage(List.<AbstractOperation>of(
                        new AttributeOperation(book, "subtitle", null, "the second edition")), log), log);

        // Merge the branch across into trunk. The algebra runs client-side — the branch's changes since the fork,
        // re-recorded over trunk head — exactly as the tour and the workbench do it; the server records the edge.
        List<AbstractOperation> branchChanges = service.getChanges(PROJECT, fork, branchHead);
        List<AbstractOperation> trunkChanges = service.getChanges(PROJECT, fork, trunkHead);
        Project mergeWorkspace = service.checkout(PROJECT, "second-edition").project();
        MergeResult merged = new Merger().merge(mergeWorkspace, branchChanges, trunkChanges, new PreferLocalPolicy());

        VersionId mergeVersion = client.commitMerge(PROJECT, Branch.DEFAULT, trunkHead, branchHead,
                new ChangePackage(merged.mergedPending(), log), log, null);

        // The graph, read back the way a history view reads it — over HTTP, through the same `history` route the
        // workbench uses — because an edge the server stores but does not report is an edge nobody can draw.
        VersionSummary recorded = versionOf(Branch.DEFAULT, mergeVersion);
        assertNotNull(recorded.mergedFrom(), "a merge commit must carry its second parent");
        assertEquals(branchHead, recorded.mergedFrom());
        assertTrue(recorded.isMerge());
        assertEquals(trunkHead, recorded.previous(), "…and its first parent is still the branch head it landed on");

        // The state: trunk carries both sides' work, and the merged-from branch is untouched.
        Project trunk = service.checkout(PROJECT, Branch.DEFAULT).project();
        assertEquals("the second edition", trunk.element(book).getAttribute("subtitle"));
        Project branch = service.checkout(PROJECT, "second-edition").project();
        assertEquals(branchHead, service.headOf(PROJECT, "second-edition"));
        assertEquals("Foundation", branch.element(book).getAttribute("title"),
                "merging across must not rewrite the branch that was merged in");
    }

    @Test
    void anOrdinaryCommitStillHasNoSecondParent() {
        // The negative half of the graph assertion: `mergedFrom` must stay null unless a merge asked for it, or a
        // history reader cannot tell a merge from a commit.
        VersionId base = client.share(PROJECT, seed(), log);
        VersionId next = client.commit(PROJECT, Branch.DEFAULT, base, retitle("Foundation", "Foundation II"), log);

        assertEquals(null, versionOf(Branch.DEFAULT, next).mergedFrom());
        assertTrue(!versionOf(Branch.DEFAULT, next).isMerge());
    }

    /** One version's summary, read back over HTTP from the branch's history. */
    private VersionSummary versionOf(String branch, VersionId id) {
        return client.history(PROJECT, branch).stream()
                .filter(v -> v.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no version " + id.value() + " in the history of " + branch));
    }

    @Test
    void aMergeCommitOnAStaleBaseIsRefusedLikeAnyOtherCommit() {
        VersionId fork = client.share(PROJECT, seed(), log);
        client.createBranch(PROJECT, "second-edition", fork);
        VersionId branchHead = client.commit(PROJECT, "second-edition", fork,
                retitle("Foundation", "branch edit"), log);
        client.commit(PROJECT, Branch.DEFAULT, fork, retitle("Foundation", "trunk moved on"), log);

        // `fork` is no longer trunk's head. A merge is a commit, so it must lose the optimistic race too — the
        // guarantee that would quietly disappear if merging had been given its own unconditional path.
        assertThrows(RuntimeException.class, () -> client.commitMerge(PROJECT, Branch.DEFAULT, fork, branchHead,
                retitle("Foundation", "merged"), log, null));
    }
}
