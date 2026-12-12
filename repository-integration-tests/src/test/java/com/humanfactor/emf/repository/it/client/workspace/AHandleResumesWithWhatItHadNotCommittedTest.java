package com.humanfactor.emf.repository.it.client.workspace;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspaceProject;
import com.humanfactor.emf.repository.clientkit.emf.workspace.KeptCopy;
import com.humanfactor.emf.repository.clientkit.emf.workspace.Resumed;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A handle opened from a copy kept with the operations it had not committed
 * ({@link EmfWorkspaceProject#keepWithPending}, {@link EmfWorkspace#resume}).
 *
 * <p>Asked for by an embedder (Bindery's Vellum engine): an offline client's Save keeps the user's edits without
 * committing them, and they must still be there, and still be sent, after the client closes and opens the project
 * again. These tests hold what makes that safe: the edits come back pending rather than as committed state, the
 * next push sends them once, the server's newer commits are left to an update the user runs, a commit in flight
 * keeps its token, and a copy is never paired with a batch kept for another copy.
 */
class AHandleResumesWithWhatItHadNotCommittedTest {

    private static final String PROJECT = "library";

    @TempDir
    Path dir;

    private EPackage metamodel;
    private RepositoryService service;

    @BeforeEach void setUp() {
        metamodel = buildMetamodel();
        service = new RepositoryService(new InMemoryPersistenceProvider());
    }

    @Test void theEditsComeBackPendingAndThePushSendsThem() {
        EmfWorkspaceProject ada = workspace("ada").share(PROJECT, seed(), metamodel, "seed");
        retitle(ada, "b0", "draft");
        KeptCopy kept = ada.keepWithPending(dir.resolve("library.xmi"));
        int pending = ada.space().pendingOperations().size();
        ada.close();

        Resumed resumed = workspace("ada").resume(PROJECT, metamodel, kept);

        assertTrue(resumed.fromTheKeptCopy(), () -> "fell back: " + resumed.fullCheckoutBecause());
        EmfWorkspaceProject again = resumed.project();
        assertEquals("draft", titleOf(again, "b0"), "the copy holds the edit");
        assertTrue(again.dirty(), "and it is still uncommitted, not taken for committed state");
        assertEquals(pending, again.space().pendingOperations().size(), "the batch as it was kept, not applied twice");
        assertEquals(kept.version(), again.baseVersion());

        again.push("ada's draft");

        assertFalse(again.dirty());
        assertEquals("draft", titleOf(workspace("bob").checkout(PROJECT, metamodel), "b0"));
    }

    @Test void whatTheServerGainedMeanwhileWaitsForAnUpdate() {
        EmfWorkspaceProject ada = workspace("ada").share(PROJECT, seed(), metamodel, "seed");
        retitle(ada, "b0", "Ada's");
        KeptCopy kept = ada.keepWithPending(dir.resolve("library.xmi"));
        ada.close();
        EmfWorkspaceProject bob = workspace("bob").checkout(PROJECT, metamodel);
        retitle(bob, "b1", "Bob's");
        bob.push("bob retitles the other book");

        EmfWorkspaceProject again = workspace("ada").resume(PROJECT, metamodel, kept).project();

        assertEquals(kept.version(), again.baseVersion(), "not caught up over the user's uncommitted work");
        assertEquals("B", titleOf(again, "b1"));
        again.update();
        assertEquals("Bob's", titleOf(again, "b1"));
        assertEquals("Ada's", titleOf(again, "b0"), "the update kept the uncommitted edit");
        again.push("ada's edit, after bob's");

        EmfWorkspaceProject carol = workspace("carol").checkout(PROJECT, metamodel);
        assertEquals("Ada's", titleOf(carol, "b0"));
        assertEquals("Bob's", titleOf(carol, "b1"));
    }

    @Test void aCommitInFlightKeepsItsToken() {
        EmfWorkspaceProject ada = workspace("ada").share(PROJECT, seed(), metamodel, "seed");
        retitle(ada, "b0", "sent, not acknowledged");
        CommitToken inFlight = ada.space().currentCommitToken();
        KeptCopy kept = ada.keepWithPending(dir.resolve("library.xmi"));
        ada.close();

        EmfWorkspaceProject again = workspace("ada").resume(PROJECT, metamodel, kept).project();

        assertEquals(inFlight, again.space().commitToken(),
                "so a retry of a commit the server may already have applied is de-duplicated, not applied twice");
    }

    @Test void aLaterSaveReplacesTheBatchAndACleanKeepRemovesIt() throws Exception {
        Path file = dir.resolve("library.xmi");
        EmfWorkspaceProject ada = workspace("ada").share(PROJECT, seed(), metamodel, "seed");
        retitle(ada, "b0", "first");
        ada.keepWithPending(file);
        retitle(ada, "b0", "second");
        ada.keepWithPending(file);
        assertEquals(1, batches(), "one batch, the one for the copy in place");

        KeptCopy kept = ada.keepWithPending(file);
        EmfWorkspaceProject again = workspace("ada").resume(PROJECT, metamodel, kept).project();
        assertEquals("second", titleOf(again, "b0"));
        again.push("both edits");
        again.keep(file);

        assertEquals(0, batches(), "a clean copy has no batch");
        assertFalse(workspace("ada").resume(PROJECT, metamodel, again.keep(file)).project().dirty());
        ada.close();
    }

    @Test void aCopyIsNeverPairedWithABatchKeptForAnotherCopy() throws Exception {
        // What a session that died between writing the batch and moving the copy over the old one leaves: the
        // old copy in place, and beside it a batch for a copy that never arrived. The old copy is clean and
        // committed; were it paired with that batch, edits it does not hold would be sent as though it did.
        Path file = dir.resolve("library.xmi");
        EmfWorkspaceProject ada = workspace("ada").share(PROJECT, seed(), metamodel, "seed");
        KeptCopy clean = ada.keep(file);
        String cleanCopy = Files.readString(file);
        retitle(ada, "b0", "never arrived");
        ada.keepWithPending(file);
        Files.writeString(file, cleanCopy);
        assertEquals(1, batches(), "the batch for the copy that never arrived is still there");

        EmfWorkspaceProject again = workspace("ada").resume(PROJECT, metamodel, clean).project();

        assertFalse(again.dirty(), "the copy in place is resumed as what it is");
        assertEquals("A", titleOf(again, "b0"));
        assertNotEquals("never arrived", titleOf(again, "b0"));
        ada.close();
    }

    @Test void aCleanHandleKeepsAsKeepDoes() throws Exception {
        EmfWorkspaceProject ada = workspace("ada").share(PROJECT, seed(), metamodel, "seed");
        KeptCopy kept = ada.keepWithPending(dir.resolve("library.xmi"));

        assertEquals(0, batches());
        assertFalse(workspace("ada").resume(PROJECT, metamodel, kept).project().dirty());
        ada.close();
    }

    @Test void theServerNeedNotAnswerForASave() {
        // An offline client saves while disconnected; the history the copy records is what the handle already knew.
        boolean[] down = {false};
        EmfWorkspaceProject ada = EmfWorkspace.of(unless(down, InProcessServerConnection.of(service)), "ada",
                Clock.systemUTC()).share(PROJECT, seed(), metamodel, "seed");
        retitle(ada, "b0", "written offline");
        down[0] = true;

        KeptCopy kept = ada.keepWithPending(dir.resolve("library.xmi"));
        ada.close();
        down[0] = false;

        assertNotNull(kept.lineage(), "the copy still records which history it belongs to");
        Resumed resumed = workspace("ada").resume(PROJECT, metamodel, kept);
        assertTrue(resumed.fromTheKeptCopy(), () -> "fell back: " + resumed.fullCheckoutBecause());
        assertEquals("written offline", titleOf(resumed.project(), "b0"));
        assertTrue(resumed.project().dirty());
    }

    @Test void aSaveAfterAPushStillKnowsItsHistory() {
        // The push moves the base past what the handle learned when it opened; the save after the server stops
        // answering must still record the history at the new base.
        boolean[] down = {false};
        EmfWorkspaceProject ada = EmfWorkspace.of(unless(down, InProcessServerConnection.of(service)), "ada",
                Clock.systemUTC()).share(PROJECT, seed(), metamodel, "seed");
        retitle(ada, "b0", "pushed");
        ada.push("first");
        retitle(ada, "b1", "written offline");
        down[0] = true;

        KeptCopy kept = ada.keepWithPending(dir.resolve("library.xmi"));
        ada.close();
        down[0] = false;

        assertNotNull(kept.lineage(), "the copy still records which history it belongs to");
        Resumed resumed = workspace("ada").resume(PROJECT, metamodel, kept);
        assertTrue(resumed.fromTheKeptCopy(), () -> "fell back: " + resumed.fullCheckoutBecause());
        assertEquals("pushed", titleOf(resumed.project(), "b0"));
        assertEquals("written offline", titleOf(resumed.project(), "b1"));
        assertTrue(resumed.project().dirty());
    }

    // ---- fixtures ----------------------------------------------------------------------------------------

    /** {@code inner}, except that its endpoint refuses every call while {@code down[0]} is set. */
    private static ServerConnection unless(boolean[] down, ServerConnection inner) {
        RepositoryEndpoint endpoint = (RepositoryEndpoint) Proxy.newProxyInstance(
                RepositoryEndpoint.class.getClassLoader(), new Class<?>[] {RepositoryEndpoint.class},
                (proxy, method, args) -> {
                    if (down[0]) {
                        throw new java.io.UncheckedIOException(new java.net.ConnectException("server unreachable"));
                    }
                    try {
                        return method.invoke(inner.endpoint(), args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        return new ServerConnection() {
            @Override public RepositoryEndpoint endpoint() {
                return endpoint;
            }

            @Override public com.humanfactor.emf.repository.api.CheckoutResult checkout(String projectId) {
                return inner.checkout(projectId);
            }

            @Override public com.humanfactor.emf.repository.version.VersionId share(String projectId,
                    com.humanfactor.emf.repository.model.Project initial,
                    com.humanfactor.emf.repository.change.LogMessage log) {
                return inner.share(projectId, initial, log);
            }
        };
    }

    private long batches() throws Exception {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().startsWith("library.xmi.pending-")).count();
        }
    }

    private EmfWorkspace workspace(String clientId) {
        return EmfWorkspace.of(InProcessServerConnection.of(service), clientId, Clock.systemUTC());
    }

    private static EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/resume-pending");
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

    /** Two books, so two users can each retitle one without a conflict. */
    private static InMemoryProject seed() {
        InMemoryProject p = new InMemoryProject();
        for (String[] book : List.of(new String[] {"b0", "A"}, new String[] {"b1", "B"})) {
            InMemoryModelElement element = new InMemoryModelElement(ModelElementId.fromString(book[0]), "Book");
            element.setAttribute("title", book[1]);
            p.addElement(element);
        }
        return p;
    }

    private static void retitle(EmfWorkspaceProject p, String id, String to) {
        p.edit(res -> {
            EObject book = res.getEObject(id);
            book.eSet(book.eClass().getEStructuralFeature("title"), to);
        });
    }

    private static String titleOf(EmfWorkspaceProject p, String id) {
        EObject book = p.eObject(id);
        return (String) book.eGet(book.eClass().getEStructuralFeature("title"));
    }
}
