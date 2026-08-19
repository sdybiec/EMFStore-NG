package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Version;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;

/**
 * The EMF driver as "the other realization of the same edit intents" (design note §"Option 2"). Instead of the neutral
 * {@link com.humanfactor.emf.repository.client.ApiChangeRecorder}, each client drives ordinary EMF edits ({@code eSet},
 * {@code EcoreUtil.create}, containment) on a live {@code XMIResource} with a {@link NotificationChangeRecorder}
 * installed — which translates the EMF notifications into the <b>same</b> neutral operations, onto the same
 * {@link ProjectSpace}. Those operations then commit, rebase, and merge through the identical
 * {@link SynchronizationController} / {@link RepositoryService} stack the torture harness uses.
 *
 * <p>So the whole operation-algebra correctness the harness proves for hand-built neutral edits — convergence,
 * referential integrity, serial-replay, and clean invertibility — holds for the EMF-recorded path too, through
 * concurrent merges. The write-through {@link EmfProject} keeps the recorded model and the pending list in lock-step;
 * the recorder is suspended while an {@code update()} applies an incoming span so those mutations are not echoed back
 * as new local edits.
 */
class EmfDrivenConvergenceTest {

    private static final LogMessage LOG = new LogMessage("emf", Instant.ofEpochSecond(1_000), "emf edit");
    private static final String PROJECT = "emf-topology";

    /** One EMF-driven client: a materialized XMIResource, a notification recorder, and the sync controller. */
    private static final class EmfClient {
        final String name;
        final XMIResource resource;
        final EClass nodeClass;
        final EmfProject project;
        final ProjectSpace space;
        final NotificationChangeRecorder recorder;
        final SynchronizationController controller;

        EmfClient(String name, RepositoryService service, EmfModelMapper mapper, EPackage topology) {
            this.name = name;
            CheckoutResult co = service.checkout(PROJECT);
            ResourceSet rs = mapper.newResourceSet(topology);
            this.resource = mapper.toResource(co.project(), topology, rs, URI.createURI("emf-" + name + ".xmi"));
            this.nodeClass = (EClass) topology.getEClassifier("Node");
            this.project = new EmfProject(resource, topology);
            this.space = new ProjectSpace(PROJECT, project, co.version());
            this.recorder = new NotificationChangeRecorder(resource);
            recorder.install(space);
            this.controller = new SynchronizationController(service, space);
        }

        EObject node(String id) {
            return resource.getEObject(id);
        }

        void setAttribute(String id, String feature, Object value) {
            node(id).eSet(nodeClass.getEStructuralFeature(feature), value);
        }

        void setSingleRef(String id, String feature, String targetId) {
            node(id).eSet(nodeClass.getEStructuralFeature(feature), node(targetId));
        }

        void addRef(String id, String feature, String targetId) {
            list(id, feature).add(node(targetId));
        }

        void removeRef(String id, String feature, String targetId) {
            list(id, feature).remove(node(targetId));
        }

        void moveRef(String id, String feature, String targetId, int newIndex) {
            list(id, feature).move(newIndex, node(targetId));
        }

        @SuppressWarnings("unchecked")
        private org.eclipse.emf.common.util.EList<EObject> list(String id, String feature) {
            return (org.eclipse.emf.common.util.EList<EObject>)
                    node(id).eGet(nodeClass.getEStructuralFeature(feature));
        }

        /** Creates a root Node with a fixed id and a name, recorded as a Create. */
        void createNode(String id, String nameValue) {
            EObject n = EcoreUtil.create(nodeClass);
            resource.setID(n, id); // fix the id before the create notification, so the recorder reports it
            n.eSet(nodeClass.getEStructuralFeature("name"), nameValue);
            resource.getContents().add(n);
        }

        void syncWithRebase() {
            for (int attempt = 0; attempt < 16; attempt++) {
                CommitResult r = controller.commit(LOG);
                if (r.status() == CommitResult.Status.COMMITTED
                        || r.status() == CommitResult.Status.NOTHING_TO_COMMIT) {
                    return;
                }
                suspendedUpdate(() -> controller.update(new PreferLocalPolicy())); // rebase onto head
            }
            throw new IllegalStateException(name + " did not converge its commit");
        }

        void drain() {
            for (int attempt = 0; attempt < 16; attempt++) {
                if (suspendedUpdate(controller::update).status() == UpdateResult.Status.UP_TO_DATE) {
                    return;
                }
            }
            throw new IllegalStateException(name + " did not reach head");
        }

        /** Runs an update while the recorder is suspended, so applying the incoming span echoes no local edits. */
        private UpdateResult suspendedUpdate(java.util.function.Supplier<UpdateResult> update) {
            recorder.suspend();
            try {
                return update.get();
            } finally {
                recorder.resume();
            }
        }

        Project mappedState(EmfModelMapper mapper) {
            return mapper.toProject(resource);
        }
    }

    @Test
    void concurrentEmfClientsConvergeAndTheHistoryInvertsCleanly() throws Exception {
        EmfModelMapper mapper = new EmfModelMapper();
        EPackage topology = mapper.loadMetamodel(mapper.newResourceSet(), topologyEcore()).get(0);

        // Seed three Nodes and share them.
        ResourceSet seedRs = mapper.newResourceSet(topology);
        XMIResource seed = (XMIResource) seedRs.createResource(URI.createURI("seed.xmi"));
        EClass nodeClass = (EClass) topology.getEClassifier("Node");
        for (String id : List.of("n0", "n1", "n2")) {
            EObject n = EcoreUtil.create(nodeClass);
            seed.setID(n, id);
            n.eSet(nodeClass.getEStructuralFeature("name"), "orig-" + id);
            seed.getContents().add(n);
        }
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        Version baseVersion = service.share(PROJECT, mapper.toProject(seed), LOG);

        EmfClient a = new EmfClient("a", service, mapper, topology);
        EmfClient b = new EmfClient("b", service, mapper, topology);

        // Offline, overlapping EMF edits — a and b collide on n0.name (forcing a rebase/merge) and each add
        // non-conflicting edits and a fresh element, so the merge mixes attribute sets and creates.
        a.setAttribute("n0", "name", "a-name");
        a.setAttribute("n1", "description", "a-desc");
        a.createNode("na", "created-by-a");

        b.setAttribute("n0", "name", "b-name");
        b.setAttribute("n2", "description", "b-desc");
        b.createNode("nb", "created-by-b");

        // a commits first; b's commit is rejected against the moved head and rebases (PreferLocal) before retrying.
        a.syncWithRebase();
        b.syncWithRebase();
        a.drain();
        b.drain();

        Project head = service.checkout(PROJECT).project();
        assertEquals(head, a.mappedState(mapper), "client a's EMF model did not converge to head");
        assertEquals(head, b.mappedState(mapper), "client b's EMF model did not converge to head");
        assertTrue(head.contains(ModelElementId.fromString("na")), "a's created node reached head");
        assertTrue(head.contains(ModelElementId.fromString("nb")), "b's created node reached head");

        // The same oracle the neutral harness uses: referential integrity, serial replay, clean invertibility —
        // now over EMF-recorded operations that went through concurrent merges.
        ConvergenceOracle.assertReferentiallyConsistent(head);
        ConvergenceOracle.assertSerialReplayReproducesHead(service, PROJECT, baseVersion.id(), head);
        ConvergenceOracle.assertHistoryReversesToBase(service, PROJECT, baseVersion.id());
    }

    @Test
    void emfSingleReferenceEditsConvergeAndInvertThroughAMerge() throws Exception {
        // Single references (topology's {@code singleRef}: plain, no opposite) exercise the SingleReferenceOperation
        // path through EMF + a merge. Multi-valued references are deliberately not driven through this write-through
        // EMF path: the neutral model embraces duplicate reference values (the ordered-convergence work, #2b), but EMF
        // EReferences are unique-constrained, so replaying a merge's neutral ops onto a live EMF model can trip EMF's
        // EList "no duplicates" constraint — a real EMF-vs-neutral impedance, out of scope here.
        EmfModelMapper mapper = new EmfModelMapper();
        EPackage topology = mapper.loadMetamodel(mapper.newResourceSet(), topologyEcore()).get(0);
        EClass nodeClass = (EClass) topology.getEClassifier("Node");

        ResourceSet seedRs = mapper.newResourceSet(topology);
        XMIResource seed = (XMIResource) seedRs.createResource(URI.createURI("seed-refs.xmi"));
        for (String id : List.of("n0", "n1", "n2", "n3")) {
            EObject n = EcoreUtil.create(nodeClass);
            seed.setID(n, id);
            n.eSet(nodeClass.getEStructuralFeature("name"), "orig-" + id);
            seed.getContents().add(n);
        }
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        Version baseVersion = service.share(PROJECT, mapper.toProject(seed), LOG);

        EmfClient a = new EmfClient("a", service, mapper, topology);
        EmfClient b = new EmfClient("b", service, mapper, topology);

        // a and b collide on n0.singleRef, and each sets a non-conflicting single reference elsewhere.
        a.setSingleRef("n0", "singleRef", "n1");
        a.setSingleRef("n2", "singleRef", "n3");
        b.setSingleRef("n0", "singleRef", "n2");
        b.setSingleRef("n3", "singleRef", "n1");

        a.syncWithRebase();
        b.syncWithRebase();
        a.drain();
        b.drain();

        Project head = service.checkout(PROJECT).project();
        assertEquals(head, a.mappedState(mapper), "client a's EMF model did not converge to head");
        assertEquals(head, b.mappedState(mapper), "client b's EMF model did not converge to head");
        ConvergenceOracle.assertReferentiallyConsistent(head);
        ConvergenceOracle.assertSerialReplayReproducesHead(service, PROJECT, baseVersion.id(), head);
        ConvergenceOracle.assertHistoryReversesToBase(service, PROJECT, baseVersion.id());
    }

    private static URI topologyEcore() throws Exception {
        return URI.createFileURI(Path.of(EmfDrivenConvergenceTest.class.getResource("/models/topology.ecore").toURI())
                .toAbsolutePath().toString());
    }
}
