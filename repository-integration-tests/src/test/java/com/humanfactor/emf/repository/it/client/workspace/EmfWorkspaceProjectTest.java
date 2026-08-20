package com.humanfactor.emf.repository.it.client.workspace;

import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfPushConflictException;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspaceProject;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The EMF-flavored handle (golden-paths note §Option 2): its verbs drive the offline loop over a live EMF resource,
 * and — the point of the seam — every incoming-applying verb manages the recorder lifecycle so an applied span does
 * not echo back as a local edit.
 */
class EmfWorkspaceProjectTest {

    private static final String PROJECT = "library";
    private static final ModelElementId BOOK = ModelElementId.fromString("b0");

    private EPackage metamodel;
    private RepositoryService service;

    @BeforeEach void setUp() {
        metamodel = buildMetamodel();
        service = new RepositoryService(new InMemoryPersistenceProvider());
    }

    private ServerConnection conn() {
        return InProcessServerConnection.of(service);
    }

    private static EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/emfworkspace");
        lib.setNsPrefix("lib");
        EClass book = f.createEClass();
        book.setName("Book");
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(title);
        lib.getEClassifiers().add(book);
        return lib;
    }

    private static InMemoryProject seed(String title) {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement book = new InMemoryModelElement(BOOK, "Book");
        book.setAttribute("title", title);
        p.addElement(book);
        return p;
    }

    private static void retitle(EmfWorkspaceProject p, String to) {
        p.edit(res -> {
            EObject book = res.getEObject("b0");
            book.eSet(feature(book, "title"), to);
        });
    }

    private static String titleOf(EmfWorkspaceProject p) {
        EObject book = p.eObject("b0");
        return (String) book.eGet(feature(book, "title"));
    }

    private static EStructuralFeature feature(EObject book, String name) {
        return book.eClass().getEStructuralFeature(name);
    }

    @Test void editThroughLiveEmfPushesAndConverges() {
        EmfWorkspaceProject ada = EmfWorkspace.of(conn(), "ada", java.time.Clock.systemUTC())
                .share(PROJECT, seed("A"), metamodel, "seed");
        EmfWorkspaceProject bob = EmfWorkspace.of(conn(), "bob", java.time.Clock.systemUTC())
                .checkout(PROJECT, metamodel);
        assertEquals("A", titleOf(bob));

        // Both edit the same title offline (a real collision), through ordinary EMF — recorded automatically.
        retitle(ada, "Ada");
        retitle(bob, "Bob");
        assertTrue(ada.dirty());
        assertTrue(bob.dirty());

        ada.push("ada retitles");                              // first writer, no conflict
        bob.push("bob retitles", new PreferLocalPolicy());     // rejected → rebase (PreferLocal) → re-commit
        assertFalse(bob.dirty());
        assertEquals("Bob", titleOf(bob));

        // Ada pulls forward. The recorder is auto-suspended around the apply, so Bob's incoming edit lands in Ada's
        // live resource WITHOUT echoing back as a fresh local edit — the footgun the seam exists to kill.
        ada.update();
        assertEquals("Bob", titleOf(ada));
        assertEquals(bob.baseVersion(), ada.baseVersion());
        assertFalse(ada.dirty(), "an applied incoming span must not be re-recorded as a local edit");

        ada.close();
        bob.close();
    }

    @Test void defaultPushThrowsOnAHardConflictAndKeepsPending() {
        EmfWorkspaceProject ada = EmfWorkspace.of(conn(), "ada", java.time.Clock.systemUTC())
                .share(PROJECT, seed("A"), metamodel, "seed");
        EmfWorkspaceProject bob = EmfWorkspace.of(conn(), "bob", java.time.Clock.systemUTC())
                .checkout(PROJECT, metamodel);

        retitle(ada, "Ada");
        retitle(bob, "Bob");
        ada.push("ada retitles");

        // Bob's default push uses the aborting policy → the rebase aborts and surfaces a conflict; pending intact.
        assertThrows(EmfPushConflictException.class, () -> bob.push("bob retitles"));
        assertTrue(bob.dirty());

        ada.close();
        bob.close();
    }
}
