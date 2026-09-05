package com.humanfactor.emf.repository.clientkit.emf.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Instant;
import java.util.List;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The recorder-suspension discipline, asserted on the wrapper that exists to enforce it.
 *
 * <h2>What can go wrong, and why nothing was watching</h2>
 * With a live write-through EMF model, an {@code update()} / {@code resolve()} / {@code sync()} <em>applies</em> an
 * incoming operation span onto the model. Every applied mutation fires an EMF notification, and a listening
 * {@link NotificationChangeRecorder} re-records those notifications as fresh <em>local</em> edits — so the incoming
 * span echoes into the pending log and the next commit sends it straight back. {@link RecorderManagedController}
 * exists to make the suspend/resume bracket structural rather than remembered; its javadoc calls the manual version
 * "the single most dangerous manual step in the EMF binding".
 *
 * <p>Nothing asserted it. Before this test the class was named by no test in the tree, and the integration tests
 * that do exercise the discipline hand-roll the bracket themselves — {@code RealtimeSyncOverJettyTest:93},
 * {@code EditingDomainSyncOverJettyTest:226}, {@code StreamingCheckoutOverJettyTest:104} and
 * {@code EmfDrivenConvergenceTest:137} all write {@code recorder.suspend(); try { … } finally { recorder.resume(); }}
 * around the apply, bypassing the wrapper. That is the failure mode in {@code testing-the-apparatus.md} §2.16: a
 * refactor performed <em>for</em> safety can leave the tests where they were, still proving the manual discipline the
 * refactor was meant to retire. Deleting {@code suspended(…)} from any verb below would have gone unnoticed.
 *
 * <h2>How it is measured</h2>
 * Not by reading a flag — {@code NotificationChangeRecorder} is final and its {@code suspended} field is private, and
 * a flag is the wrong observable anyway. The endpoint stub instead performs a real EMF mutation <em>while the verb is
 * in flight</em> (from inside {@code getChanges}, which every applying verb calls, and from inside {@code commit}) and
 * samples the pending log at that instant. A mutation that does not reach the log is a mutation the recorder dropped,
 * which is exactly the property the bracket is for.
 */
class RecorderManagedControllerTest {

    private static final LogMessage LOG = new LogMessage("t", Instant.ofEpochSecond(1), "edit");
    private static final HeadlessMergePolicy POLICY = new AbortOnHardConflictPolicy();
    private static final VersionId BASE = VersionId.of("v1");
    private static final VersionId HEAD = VersionId.of("v2");

    private EClass nodeClass;
    private XMIResource resource;
    private ProjectSpace space;
    private ProbeEndpoint endpoint;
    private RecorderManagedController managed;

    @BeforeEach
    void setUp() {
        EPackage pkg = metamodel();
        ResourceSet resources = new EmfModelMapper().newResourceSet(pkg);
        resource = (XMIResource) resources.createResource(URI.createURI("live.xmi"));
        space = new ProjectSpace("P", new InMemoryProject(), BASE);
        endpoint = new ProbeEndpoint();
        // The constructor installs the recorder — that is part of what is under test, so it is not installed here.
        managed = new RecorderManagedController(
                new NotificationChangeRecorder(resource), new SynchronizationController(endpoint, space));
    }

    private EPackage metamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("probe");
        pkg.setNsURI("http://example.org/probe");
        pkg.setNsPrefix("probe");
        nodeClass = f.createEClass();
        nodeClass.setName("Node");
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        nodeClass.getEStructuralFeatures().add(title);
        pkg.getEClassifiers().add(nodeClass);
        return pkg;
    }

    /** A live EMF mutation of the kind an applied incoming span produces. */
    private void editLiveModel() {
        resource.getContents().add(EcoreUtil.create(nodeClass));
    }

    /**
     * The positive control (§2.2). Every case below reads "the pending log did not grow", and a probe that cannot
     * record anything would satisfy all of them for the wrong reason — a suspension that is really a broken fixture.
     * This pins the probe down: with the wrapper merely constructed, one live edit is one recorded operation, which
     * also asserts that the constructor installed the recorder on the controller's own {@link ProjectSpace}.
     */
    @Test
    void theConstructorInstallsTheRecorderSoAnOrdinaryLiveEditIsCaptured() {
        assertFalse(space.hasPendingOperations(), "nothing recorded before the edit");

        editLiveModel();

        assertEquals(1, space.pendingOperations().size(),
                "the probe used by every case below does reach the log when the recorder is live");
    }

    @Test
    void updateAppliesWithTheRecorderSuspended() {
        managed.update();

        assertEquals(0, endpoint.duringGetChanges,
                "an EMF mutation while update() was applying must not be recorded as a local edit");
        assertFalse(space.hasPendingOperations(), "and it is not in the log afterwards either");
    }

    @Test
    void updateUnderAPolicyAppliesWithTheRecorderSuspended() {
        managed.update(POLICY);

        assertEquals(0, endpoint.duringGetChanges);
        assertFalse(space.hasPendingOperations());
    }

    @Test
    void resolveAppliesWithTheRecorderSuspended() {
        managed.resolve(POLICY);

        assertEquals(0, endpoint.duringGetChanges);
        assertFalse(space.hasPendingOperations());
    }

    @Test
    void syncAppliesWithTheRecorderSuspended() {
        managed.sync(LOG);

        assertEquals(0, endpoint.duringGetChanges);
        assertFalse(space.hasPendingOperations());
    }

    @Test
    void syncUnderAPolicyAppliesWithTheRecorderSuspended() {
        managed.sync(LOG, POLICY);

        assertEquals(0, endpoint.duringGetChanges);
        assertFalse(space.hasPendingOperations());
    }

    /**
     * The deliberate exception, and the reason the bracket is per-verb rather than around the whole controller: a
     * commit reads the pending log and sends it upward, applying nothing locally, so there is no echo to prevent and
     * suspending would instead <em>drop</em> a concurrent edit.
     */
    @Test
    void commitKeepsTheRecorderLive() {
        editLiveModel(); // something to commit — an empty pending log never reaches the server
        int before = space.pendingOperations().size();

        managed.commit(LOG);

        assertTrue(endpoint.duringCommit > before,
                "a concurrent EMF edit during a commit is a local edit and must be recorded, not dropped; "
                        + "the log held " + before + " operations before the commit and "
                        + endpoint.duringCommit + " during it");
    }

    /**
     * {@code sync}'s internal commit runs suspended, unlike the bare {@link RecorderManagedController#commit}. The
     * asymmetry is deliberate and is pinned here so it is a decision rather than a drift: {@code sync} holds the
     * server lock across update-then-commit as one atomic verb, and a mutation recorded partway through would land
     * in a log that {@code doCommit} is about to clear on success — losing the edit. Suspending the whole span
     * refuses the edit visibly instead of accepting and then discarding it.
     */
    @Test
    void theCommitInsideSyncIsSuspendedTooBecauseSyncIsOneAtomicVerb() {
        editLiveModel();
        int before = space.pendingOperations().size();

        managed.sync(LOG);

        assertEquals(before, endpoint.duringCommit,
                "sync brackets its whole span, so its commit does not record either");
    }

    @Test
    void suspendedResumesTheRecorderEvenWhenTheOperationThrows() {
        assertThrows(IllegalStateException.class, () -> managed.suspended(() -> {
            throw new IllegalStateException("the apply blew up");
        }));

        editLiveModel();

        assertEquals(1, space.pendingOperations().size(),
                "a throwing apply must not leave the recorder deaf for the rest of the session");
    }

    /**
     * An endpoint that mutates the live EMF model from inside the two calls that bracket the interesting windows,
     * and reports how large the pending log was at each of those instants.
     */
    private final class ProbeEndpoint implements RepositoryEndpoint {

        /** Pending-log size sampled just after a live EMF edit made while an applying verb was in flight. */
        int duringGetChanges = -1;

        /** The same, sampled from inside the commit RPC. */
        int duringCommit = -1;

        @Override
        public Version commit(String projectId, String branch, VersionId expectedBase,
                              ChangePackage changePackage, LogMessage log, String owner) {
            editLiveModel();
            duringCommit = space.pendingOperations().size();
            return new Version(VersionId.of("v3"), branch, 3, expectedBase, null, changePackage, null);
        }

        @Override
        public VersionId headOf(String projectId, String branch) {
            return HEAD; // ahead of BASE, so the applying verbs take their applying path
        }

        @Override
        public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
            editLiveModel();
            duringGetChanges = space.pendingOperations().size();
            return List.of();
        }

        @Override
        public LockToken acquireLock(String projectId, String owner) {
            return new LockToken(projectId, owner, Long.MAX_VALUE, 1L);
        }

        @Override
        public void releaseLock(String projectId, LockToken token) {
            // no lock server behind this stub
        }
    }
}
