package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.drift.DriftPolicy;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * <b>The sync code does its model work on the model's thread and its waiting off it</b> (the shared-model work's
 * slice 2b).
 *
 * <p>A GUI host confines a live model to its display thread, because that is where an editor's viewers hear the
 * model's notifications, and runs sync on a worker, because a round trip on the display thread freezes the window.
 * Slice 2's threading audit found the sync code doing both on the worker: the commit's blob scan, the conflict inbox,
 * the merge. Each now marks its model work with {@code ProjectSpace#onModelThread}, and the host says where that runs.
 *
 * <p>Here the "display thread" is a single-thread executor per client, and each client's live project is
 * {@linkplain StructuredEmfProject#confine confined} to it, so any model access from the test thread, which plays
 * the worker, is recorded as a breach. The server is wrapped so that a call made <em>from</em> a model thread is
 * recorded too: a hop that swallowed its round trip would freeze the window just as surely. The sequence drives
 * every path the audit named that lives below the workbench: a validated commit, a conflicting plain update, the
 * inbox, a merging update, a clean update with drift checked, and a resolve.
 */
class ModelWorkRunsOnTheModelThreadTest {

    private static final LogMessage LOG = new LogMessage("model-thread", Instant.ofEpochSecond(3_000), "edit");
    private static final String PROJECT = "model-thread-library";
    private static final EPackage LIBRARY;
    private static final EClass LIBRARY_CLASS;
    private static final EClass BOOK;
    private static final EAttribute TITLE;
    private static final EReference BOOKS;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        LIBRARY = f.createEPackage();
        LIBRARY.setName("lib");
        LIBRARY.setNsURI("http://example.org/model-thread/library");
        LIBRARY.setNsPrefix("lib");
        BOOK = f.createEClass();
        BOOK.setName("Book");
        TITLE = f.createEAttribute();
        TITLE.setName("title");
        TITLE.setEType(EcorePackage.Literals.ESTRING);
        BOOK.getEStructuralFeatures().add(TITLE);
        LIBRARY_CLASS = f.createEClass();
        LIBRARY_CLASS.setName("Library");
        BOOKS = f.createEReference();
        BOOKS.setName("books");
        BOOKS.setEType(BOOK);
        BOOKS.setContainment(true);
        BOOKS.setUpperBound(-1);
        LIBRARY_CLASS.getEStructuralFeatures().add(BOOKS);
        LIBRARY.getEClassifiers().add(BOOK);
        LIBRARY.getEClassifiers().add(LIBRARY_CLASS);
    }

    private final List<String> breaches = new CopyOnWriteArrayList<>();
    private final List<String> callsFromAModelThread = new CopyOnWriteArrayList<>();
    private final AtomicInteger serverCalls = new AtomicInteger();
    private final Set<Thread> modelThreads = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final List<ModelThread> started = new CopyOnWriteArrayList<>();

    /** One client's model thread: runs a piece of model work there and waits, counting the hops. */
    private final class ModelThread implements Consumer<Runnable> {
        final ExecutorService executor;
        final Thread thread;
        final AtomicInteger hops = new AtomicInteger();

        ModelThread(String name) {
            executor = Executors.newSingleThreadExecutor(r -> new Thread(r, "model-" + name));
            thread = call(Thread::currentThread);
            modelThreads.add(thread);
            started.add(this);
        }

        @Override
        public void accept(Runnable work) {
            if (Thread.currentThread() == thread) {
                work.run();
                return;
            }
            hops.incrementAndGet();
            call(() -> {
                work.run();
                return null;
            });
        }

        <T> T call(Supplier<T> work) {
            try {
                return executor.submit(work::get).get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            } catch (ExecutionException failed) {
                throw failed.getCause() instanceof RuntimeException runtime ? runtime
                        : new IllegalStateException(failed.getCause());
            }
        }
    }

    /** One client: a live project confined to its model thread, and the two ways the workbench drives sync. */
    private final class Client {
        final ModelThread model;
        final StructuredEmfProject project;
        final XMIResource library;
        final ProjectSpace space;
        final NotificationChangeRecorder recorder;
        final SynchronizationController controller;
        final ControllerSyncGateway gateway;

        Client(String name, RepositoryService service, RepositoryEndpoint endpoint) {
            CheckoutResult checkout = service.checkout(PROJECT);
            model = new ModelThread(name);
            project = model.call(() -> StructuredEmfProject.of(checkout.project(), List.of(LIBRARY)));
            library = model.call(() -> project.resourceFor(LIBRARY));
            project.confine(model.thread, breach -> breaches.add(name + ": " + breach.getMessage()));
            space = new ProjectSpace(PROJECT, project, checkout.version());
            space.useModelThread(model);
            recorder = model.call(() -> {
                NotificationChangeRecorder installed = new NotificationChangeRecorder(library);
                installed.install(() -> space);
                return installed;
            });
            controller = new SynchronizationController(endpoint, space)
                    .withPreCommitValidator(validated -> {
                        validated.elementIds().forEach(id -> { }); // a validator reads the whole project
                        return List.of();
                    })
                    .withDriftDetection(DriftPolicy.refuse());
            gateway = new ControllerSyncGateway(endpoint, space, (projectId, branch) -> List.of());
        }

        void retitle(String book, String title) {
            model.call(() -> {
                library.getEObject(book).eSet(TITLE, title);
                return null;
            });
        }

        Object title(String book) {
            return model.call(() -> library.getEObject(book).eGet(TITLE));
        }

        /** An update applies incoming work to the live model; the recorder must not echo it as local edits. */
        <T> T suspended(Supplier<T> update) {
            model.call(() -> {
                recorder.suspend();
                return null;
            });
            try {
                return update.get();
            } finally {
                model.call(() -> {
                    recorder.resume();
                    return null;
                });
            }
        }

        List<String> differencesFrom(Project head) {
            return model.call(() -> ProjectDigest.differences(head, project, 6));
        }
    }

    @AfterEach
    void stopTheModelThreads() {
        started.forEach(thread -> thread.executor.shutdownNow());
    }

    @Test
    void syncDoesItsModelWorkOnTheModelThreadAndItsRoundTripsOffIt() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seed(), LOG);
        RepositoryEndpoint endpoint = watched(service);
        Client a = new Client("a", service, endpoint);
        Client b = new Client("b", service, endpoint);

        a.retitle("b0", "a's title");
        b.retitle("b0", "b's title"); // the same book: b's update will conflict
        b.retitle("b1", "b retitled b1");

        assertEquals(CommitResult.Status.COMMITTED, a.controller.commit(LOG).status(), "a's commit");
        assertEquals(UpdateResult.Status.CONFLICT, b.suspended(b.controller::update).status(),
                "b's plain update should stop at the conflict");
        assertFalse(b.gateway.conflicts().decisions().isEmpty(), "b's inbox should hold the retitle both made");
        assertEquals(UpdateResult.Status.MERGED,
                b.suspended(() -> b.controller.update(new PreferLocalPolicy())).status(), "b's merging update");
        assertEquals(CommitResult.Status.COMMITTED, b.controller.commit(LOG).status(), "b's commit");
        assertEquals(UpdateResult.Status.UPDATED, a.suspended(a.controller::update).status(), "a's update");
        assertTrue(a.suspended(() -> a.controller.resolve(new PreferLocalPolicy())).isMerged(), "a's resolve");

        Project head = service.checkout(PROJECT).project();
        assertEquals(List.of(), a.differencesFrom(head), "a did not converge to head");
        assertEquals(List.of(), b.differencesFrom(head), "b did not converge to head");
        assertEquals("b's title", a.title("b0"), "a's live model does not show the merged title");
        assertEquals("b retitled b1", a.title("b1"), "a's live model does not show b's retitle");

        assertEquals(List.of(), breaches,
                "the sync code touched a live model from the worker instead of hopping to its thread");
        assertEquals(List.of(), callsFromAModelThread,
                "the sync code waited for the server on the model's thread, which freezes a GUI's window");
        assertTrue(serverCalls.get() > 0 && a.model.hops.get() > 0 && b.model.hops.get() > 0,
                "vacuous: " + serverCalls.get() + " server calls, " + a.model.hops.get() + " and "
                        + b.model.hops.get() + " hops");
    }

    /** {@code real}, recording every call and any made from a model thread. */
    private RepositoryEndpoint watched(RepositoryEndpoint real) {
        return (RepositoryEndpoint) Proxy.newProxyInstance(RepositoryEndpoint.class.getClassLoader(),
                new Class<?>[] {RepositoryEndpoint.class}, (proxy, method, args) -> {
                    if (method.getDeclaringClass() != Object.class) {
                        serverCalls.incrementAndGet();
                        if (modelThreads.contains(Thread.currentThread())) {
                            callsFromAModelThread.add(method.getName() + " on " + Thread.currentThread().getName());
                        }
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException thrown) {
                        throw thrown.getCause();
                    }
                });
    }

    /** A library of three books, in a structure with one Model node, as the workbench shares one. */
    private static Project seed() {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(LIBRARY).createResource(URI.createURI("seed.xmi"));
        EObject library = EcoreUtil.create(LIBRARY_CLASS);
        resource.setID(library, "lib");
        resource.getContents().add(library);
        for (String id : List.of("b0", "b1", "b2")) {
            EObject book = EcoreUtil.create(BOOK);
            book.eSet(TITLE, "title of " + id);
            @SuppressWarnings("unchecked")
            EList<EObject> books = (EList<EObject>) library.eGet(BOOKS);
            books.add(book);
            resource.setID(book, id);
        }
        return mapper.toStructuredProject(resource, "Library", LIBRARY.getNsURI());
    }
}
