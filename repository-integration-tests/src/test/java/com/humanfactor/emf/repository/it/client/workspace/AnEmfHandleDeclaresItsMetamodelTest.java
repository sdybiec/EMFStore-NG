package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspaceProject;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The declaration reaches the server <b>through the SDK</b>, which is the only path an embedder actually takes.
 *
 * <h2>Why this exists beside the service-level and per-transport tests</h2>
 * {@code MetamodelSkewAtTheCommitSeamTest} pins what the server does with a declaration and
 * {@code ADeclaredMetamodelSurvivesEveryTransportTest} pins that each wire carries one. Neither says the
 * <em>client stack an embedder uses</em> ever makes one: a product does not call {@code commitDeclaring}, it calls
 * {@code push()} on a handle, and between the two sit {@code EmfWorkspace}, {@code EmfWorkspaceProject} and
 * {@code SynchronizationController}. Three layers is three places for a declaration to be accepted, stored and
 * then not passed on — the shape of the idempotency token's loss, where every layer compiled and the token
 * stopped at the last one.
 *
 * <p>So this drives the whole stack from {@code EmfWorkspace.declaring(…)} to a refusal, which only a
 * declaration that travelled the entire way can produce.
 */
class AnEmfHandleDeclaresItsMetamodelTest {

    private static final String PROJECT = "library";
    private static final String MINE = "http://example.org/library/2";
    private static final String THEIRS = "http://example.org/library/1";
    private static final ModelElementId BOOK = ModelElementId.fromString("b0");

    private EPackage metamodel;
    private RepositoryService service;

    @BeforeEach
    void setUp() {
        metamodel = buildMetamodel();
        service = new RepositoryService(new InMemoryPersistenceProvider());
    }

    private ServerConnection conn() {
        return InProcessServerConnection.of(service);
    }

    /** A project recorded under {@code MINE}, seeded through the service so the id is on the project row. */
    private void shareUnder(String metamodelId) {
        service.share(PROJECT, seed(), new com.humanfactor.emf.repository.change.LogMessage(
                "fixture", java.time.Instant.EPOCH, "seed"), metamodelId);
    }

    @Test
    void aHandleThatDeclaresTheProjectsMetamodelCommits() {
        shareUnder(MINE);
        EmfWorkspaceProject handle = EmfWorkspace.of(conn()).declaring(MINE).checkout(PROJECT, metamodel);

        retitle(handle, "declared");
        handle.push("an edit from a matching build");

        assertEquals(handle.baseVersion(), service.headOf(PROJECT, Branch.DEFAULT),
                "the matching declaration did not commit");
    }

    @Test
    void aHandleThatDeclaresAnotherOneIsRefusedThroughEveryLayerOfTheStack() {
        shareUnder(MINE);
        EmfWorkspaceProject handle = EmfWorkspace.of(conn()).declaring(THEIRS).checkout(PROJECT, metamodel);
        var head = service.headOf(PROJECT, Branch.DEFAULT);

        retitle(handle, "from the wrong build");
        CommitRejectedException refused =
                assertThrows(CommitRejectedException.class, () -> handle.push("an edit from a stale build"));

        assertEquals(CommitRejectedException.Reason.METAMODEL_SKEW, refused.reason(),
                "the declaration did not reach the server: EmfWorkspace.declaring, EmfWorkspaceProject.build or "
                        + "SynchronizationController.doCommit accepted it and did not pass it on");
        assertEquals(head, service.headOf(PROJECT, Branch.DEFAULT), "the refused push still landed a version");
        assertTrue(handle.dirty(),
                "the refused edit was discarded; a rejection must keep the work pending, as a stale base does");
    }

    /** The default is silence: a handle that declares nothing commits into a governed project as it always did. */
    @Test
    void aHandleThatDeclaresNothingIsUnaffected() {
        shareUnder(MINE);
        EmfWorkspaceProject handle = EmfWorkspace.of(conn()).checkout(PROJECT, metamodel);

        retitle(handle, "undeclared");
        handle.push("an edit from a client that does not say");

        assertEquals(handle.baseVersion(), service.headOf(PROJECT, Branch.DEFAULT));
    }

    /** And a declaration against a project with no recorded id is inert rather than refused. */
    @Test
    void andAProjectWithNoRecordedMetamodelAcceptsTheDeclaration() {
        shareUnder(null); // the three-argument share: nothing recorded
        EmfWorkspaceProject handle = EmfWorkspace.of(conn()).declaring(MINE).checkout(PROJECT, metamodel);

        retitle(handle, "declared at an ungoverned project");
        handle.push("an edit");

        assertEquals(handle.baseVersion(), service.headOf(PROJECT, Branch.DEFAULT));
    }

    private static void retitle(EmfWorkspaceProject p, String to) {
        p.edit(res -> {
            EObject book = res.getEObject("b0");
            book.eSet(book.eClass().getEStructuralFeature("title"), to);
        });
    }

    private static InMemoryProject seed() {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement book = new InMemoryModelElement(BOOK, "Book");
        book.setAttribute("title", "orig");
        p.addElement(book);
        return p;
    }

    private static EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/emfworkspace/declaring");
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
}
