package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.CheckoutResult;


import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * The tutorial's "hello world" for shared-model editing (spec §7): a server shares the Gutenberg
 * library; two EMF clients each check it out into their own write-through {@link EmfProject}; client A
 * edits a book — including its {@code BookCategory} enum — and a patron (the external {@code Person}
 * {@code p1}), then commits; client B updates and sees all of it. Proves the real {@code library220}
 * model — its enum <em>and</em> its cross-metamodel Person patrons — survives the whole share → commit →
 * getChanges → apply path. (In-process here; the same {@code SynchronizationController} drives a
 * {@code HessianRpcClient} to a {@code JettyHessianServer} unchanged — that is the next tutorial step.)
 */
class TwoClientSyncTest {

    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit the library");
    private final ModelElementId book0 = ModelElementId.fromString("b0");
    private final ModelElementId patron1 = ModelElementId.fromString("p1");

    @Test
    void clientAEditsAndCommits_clientBUpdatesAndSees() throws Exception {
        // Server: load the Gutenberg library and share it.
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet serverSet = mapper.newResourceSet();
        EPackage pkg = GutenbergLibrary.metamodel(mapper, serverSet);
        Project serverModel = mapper.toProject(GutenbergLibrary.load(mapper, serverSet));
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share("gutenberg", serverModel, log);

        // Two clients check the library out into their own live EMF models at the same base.
        Client a = checkout(mapper, pkg, service);
        Client b = checkout(mapper, pkg, service);

        // Client A edits book b0 — its title and its BookCategory enum — and a patron (the external
        // Person p1), then commits. The book and the cross-metamodel Person travel in one change set.
        a.recorder.setAttribute(book0, "title", "Grimms' Fairy Tales (annotated)");
        a.recorder.setAttribute(book0, "category", "ScienceFiction");
        a.recorder.setAttribute(patron1, "profession", "Head Librarian");
        assertEquals(CommitResult.Status.COMMITTED, a.controller.commit(log).status());

        // Client B still shows the originals; after update it sees A's edits — enum and patron included.
        assertNotEquals("ScienceFiction", b.project.element(book0).getAttribute("category"));
        assertNotEquals("Head Librarian", b.project.element(patron1).getAttribute("profession"));
        assertEquals(UpdateResult.Status.UPDATED, b.controller.update().status());
        assertEquals("Grimms' Fairy Tales (annotated)", b.project.element(book0).getAttribute("title"));
        assertEquals("ScienceFiction", b.project.element(book0).getAttribute("category"));
        assertEquals("Head Librarian", b.project.element(patron1).getAttribute("profession"));

        // And B's underlying EMF model carries the reconstructed EEnumLiteral (not a String) and the
        // edited external Person, which is really typed by the separate person metamodel.
        var emfBook = b.resource.getEObject("b0");
        var emfCategory = emfBook.eGet(emfBook.eClass().getEStructuralFeature("category"));
        assertEquals("ScienceFiction", ((org.eclipse.emf.common.util.Enumerator) emfCategory).getName());
        var emfPatron = b.resource.getEObject("p1");
        assertEquals("Person", emfPatron.eClass().getName());
        assertEquals("Head Librarian", emfPatron.eGet(emfPatron.eClass().getEStructuralFeature("profession")));
    }

    private record Client(EmfProject project, XMIResource resource,
                          ProjectSpace space, SynchronizationController controller, ApiChangeRecorder recorder) {}

    private Client checkout(EmfModelMapper mapper, EPackage pkg, RepositoryService service) {
        CheckoutResult co = service.checkout("gutenberg");
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = mapper.toResource(co.project(), pkg, rs, URI.createURI("client.library"));
        EmfProject project = new EmfProject(resource, pkg);
        ProjectSpace space = new ProjectSpace("gutenberg", project, co.version());
        SynchronizationController controller = new SynchronizationController(service, space);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        return new Client(project, resource, space, controller, recorder);
    }
}
