package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The tutorial's branching story (spec §6, §9): the shared Gutenberg library grows a {@code feature}
 * branch beside {@code trunk}, the two diverge, and a branch's work is <b>merged across</b> into trunk.
 * A cross-branch merge is the same operation algebra as an ordinary update, aimed sideways: take the
 * feature branch's changes since the branch point, re-record them over trunk's head (resolving any
 * collision with a merge policy), and commit the survivors onto trunk. Runs on the real
 * {@code library220} model through EMF clients, in-process for determinism.
 *
 * <p>Non-overlapping branch work integrates untouched; an edit made to the same book on both branches is
 * a conflict the merge policy resolves — take the feature branch's value ({@link PreferLocalPolicy}, the
 * side being merged in) or keep trunk's ({@link PreferIncomingPolicy}). The feature branch itself is never
 * altered by merging it into trunk.
 */
class BranchMergeSyncTest {

    private static final String PROJECT = "gutenberg";
    private final ModelElementId book0 = ModelElementId.fromString("b0");
    private final ModelElementId book1 = ModelElementId.fromString("b1");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit a book");

    private EmfModelMapper mapper;
    private EPackage pkg;
    private RepositoryService service;
    private VersionId branchPoint;

    @BeforeEach
    void shareAndBranch() throws Exception {
        mapper = new EmfModelMapper();
        ResourceSet serverSet = mapper.newResourceSet();
        pkg = GutenbergLibrary.metamodel(mapper, serverSet);
        Project serverModel = mapper.toProject(GutenbergLibrary.load(mapper, serverSet));
        service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, serverModel, log);
        branchPoint = service.headOf(PROJECT, Branch.DEFAULT); // v0 — where feature will fork from trunk
        service.createBranch(PROJECT, branchPoint, "feature");
    }

    @Test
    void nonOverlappingBranchWorkMergesIntoTrunk() {
        edit(Branch.DEFAULT, "trunk-user", book0, "trunk retitles b0");     // trunk edits book b0
        edit("feature", "feature-user", book1, "feature retitles b1");      // feature edits book b1

        mergeFeatureIntoTrunk(new PreferLocalPolicy()); // no overlap → policy never consulted

        // Trunk now carries both branches' work; the feature branch keeps only its own.
        Project trunk = head(Branch.DEFAULT);
        assertEquals("trunk retitles b0", trunk.element(book0).getAttribute("title"));
        assertEquals("feature retitles b1", trunk.element(book1).getAttribute("title"));

        Project feature = head("feature");
        assertEquals("A Study of Fairy Tales", feature.element(book0).getAttribute("title")); // trunk's edit didn't leak
        assertEquals("feature retitles b1", feature.element(book1).getAttribute("title"));

        assertEquals(Set.of("trunk", "feature"), branchNames());
    }

    @Test
    void overlappingBranchEditsMergedInFavorOfTheFeatureBranch() {
        edit(Branch.DEFAULT, "trunk-user", book0, "trunk-b0");
        editTwo("feature", "feature-user", book0, "feature-b0", book1, "feature-b1");

        mergeFeatureIntoTrunk(new PreferLocalPolicy()); // local == the feature branch being merged in → it wins

        Project trunk = head(Branch.DEFAULT);
        assertEquals("feature-b0", trunk.element(book0).getAttribute("title")); // collision → feature won
        assertEquals("feature-b1", trunk.element(book1).getAttribute("title")); // no collision → merged
    }

    @Test
    void overlappingBranchEditsMergedInFavorOfTrunk() {
        edit(Branch.DEFAULT, "trunk-user", book0, "trunk-b0");
        editTwo("feature", "feature-user", book0, "feature-b0", book1, "feature-b1");

        mergeFeatureIntoTrunk(new PreferIncomingPolicy()); // incoming == trunk's own changes → trunk wins

        Project trunk = head(Branch.DEFAULT);
        assertEquals("trunk-b0", trunk.element(book0).getAttribute("title"));  // collision → trunk kept
        assertEquals("feature-b1", trunk.element(book1).getAttribute("title")); // non-colliding still merged
    }

    /**
     * Merges the feature branch into trunk: the feature branch's changes since the branch point are the
     * side being re-recorded (the merge's "local"), trunk's own changes since the branch point are the
     * "incoming"; the survivors of the policy commit onto trunk head as one merge commit.
     */
    private Version mergeFeatureIntoTrunk(HeadlessMergePolicy policy) {
        VersionId trunkHead = service.headOf(PROJECT, Branch.DEFAULT);
        VersionId featureHead = service.headOf(PROJECT, "feature");
        List<AbstractOperation> featureChanges = service.getChanges(PROJECT, branchPoint, featureHead);
        List<AbstractOperation> trunkChanges = service.getChanges(PROJECT, branchPoint, trunkHead);

        Project workspace = service.checkout(PROJECT, "feature").project(); // feature-head state, throwaway
        MergeResult result = new Merger().merge(workspace, featureChanges, trunkChanges, policy);

        return service.commit(PROJECT, Branch.DEFAULT, trunkHead,
                new ChangePackage(result.mergedPending(), log), log);
    }

    // ---- editing helpers -------------------------------------------------------

    private void edit(String branch, String clientId, ModelElementId element, String title) {
        Client c = checkout(branch, clientId);
        c.recorder.setAttribute(element, "title", title);
        c.controller.commit(log);
    }

    private void editTwo(String branch, String clientId, ModelElementId e1, String t1, ModelElementId e2, String t2) {
        Client c = checkout(branch, clientId);
        c.recorder.setAttribute(e1, "title", t1);
        c.recorder.setAttribute(e2, "title", t2);
        c.controller.commit(log);
    }

    private Project head(String branch) {
        return service.checkout(PROJECT, branch).project();
    }

    private Set<String> branchNames() {
        return service.getBranches(PROJECT).stream().map(Branch::name).collect(Collectors.toSet());
    }

    private record Client(SynchronizationController controller, ApiChangeRecorder recorder) {}

    private Client checkout(String branch, String clientId) {
        CheckoutResult co = service.checkout(PROJECT, branch);
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = mapper.toResource(co.project(), pkg, rs, URI.createURI(clientId + ".library"));
        EmfProject project = new EmfProject(resource, pkg);
        ProjectSpace space = new ProjectSpace(PROJECT, project, co.version());
        SynchronizationController controller = new SynchronizationController(
                service, space, branch, new FineGrainedConflictDetection(), clientId);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        return new Client(controller, recorder);
    }
}
