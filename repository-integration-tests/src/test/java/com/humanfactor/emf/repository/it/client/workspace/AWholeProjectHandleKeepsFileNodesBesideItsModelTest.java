package com.humanfactor.emf.repository.it.client.workspace;

import com.humanfactor.emf.repository.api.BlobRef;
import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspaceProject;
import com.humanfactor.emf.repository.clientkit.emf.workspace.KeptCopy;
import com.humanfactor.emf.repository.clientkit.emf.workspace.Resumed;
import com.humanfactor.emf.repository.clientkit.files.Attachment;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.humanfactor.emf.repository.clientkit.testkit.InMemoryBlobTransport;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.RepositoryReachableBlobs;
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

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A whole-project EMF handle ({@link EmfWorkspaceProject}) keeps {@code File} nodes beside its model, so attachment
 * content uploaded as blobs is named by a node the server's blob collection sees ({@link RepositoryReachableBlobs}),
 * while the EMF resource holds only the domain model. The nodes travel like the model's own edits: committed,
 * checked out, updated, reverted, and kept with a copy, pending or not.
 */
class AWholeProjectHandleKeepsFileNodesBesideItsModelTest {

    private static final String PROJECT = "library";
    private static final byte[] COVER = "cover image".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path dir;

    private EPackage metamodel;
    private RepositoryService service;
    private final InMemoryBlobTransport blobs = new InMemoryBlobTransport();

    @BeforeEach void setUp() {
        metamodel = buildMetamodel();
        service = new RepositoryService(new InMemoryPersistenceProvider());
    }

    @Test void aCommittedFileNodeKeepsItsBlobAndStaysOutOfTheModel() {
        EmfWorkspaceProject ada = workspace("ada").declaring(metamodel.getNsURI()).share(PROJECT, seed(), metamodel,
                "seed");
        BlobService files = new BlobService(ada.files(), blobs);

        Attachment cover = files.attach("", "cover.png", COVER, "image/png");
        assertTrue(ada.dirty(), "the node is a pending operation");
        files.uploadPending();
        ada.push("a cover");

        assertTrue(new RepositoryReachableBlobs(service).reachable().contains(new BlobRef(cover.blobHash())),
                "the server keeps the blob");
        assertEquals(2, ada.resource().getContents().size(), "the model holds only its books");
        assertEquals(List.of(cover), files.list(""));
    }

    @Test void anotherClientChecksOutAndUpdatesToTheFileNodes() {
        EmfWorkspaceProject ada = workspace("ada").share(PROJECT, seed(), metamodel, "seed");
        EmfWorkspaceProject bob = workspace("bob").checkout(PROJECT, metamodel);
        BlobService adasFiles = new BlobService(ada.files(), blobs);
        Attachment cover = adasFiles.attach("", "cover.png", COVER, "image/png");
        adasFiles.uploadPending();
        ada.push("a cover");

        bob.update();
        EmfWorkspaceProject carol = workspace("carol").checkout(PROJECT, metamodel);

        assertEquals(List.of(cover), bob.files().list(""));
        assertEquals(List.of(cover), carol.files().list(""));
        assertArrayEquals(COVER, new BlobService(carol.files(), blobs).open(carol.files().list("").get(0)));
        assertEquals(2, carol.resource().getContents().size());
    }

    @Test void anUncommittedFileNodeIsKeptWithThePendingCopyAndSentOnceResumed() {
        EmfWorkspaceProject ada = workspace("ada").share(PROJECT, seed(), metamodel, "seed");
        Attachment cover = new BlobService(ada.files(), blobs).attach("", "cover.png", COVER, "image/png");
        retitle(ada, "b0", "draft");
        KeptCopy kept = ada.keepWithPending(dir.resolve("library.xmi"));
        ada.close();

        Resumed resumed = workspace("ada").resume(PROJECT, metamodel, kept);

        assertTrue(resumed.fromTheKeptCopy(), () -> "fell back: " + resumed.fullCheckoutBecause());
        EmfWorkspaceProject again = resumed.project();
        assertEquals(List.of(cover), again.files().list(""));
        assertTrue(again.dirty());
        BlobService files = new BlobService(again.files(), blobs);
        blobs.putBlob(COVER);
        again.push("draft and cover");
        assertTrue(new RepositoryReachableBlobs(service).reachable().contains(new BlobRef(cover.blobHash())));
        assertEquals(List.of(cover), workspace("bob").checkout(PROJECT, metamodel).files().list(""));
        assertEquals(List.of(cover), files.list(""));
    }

    @Test void aCommittedFileNodeIsKeptWithACleanCopy() {
        EmfWorkspaceProject ada = workspace("ada").share(PROJECT, seed(), metamodel, "seed");
        BlobService files = new BlobService(ada.files(), blobs);
        Attachment cover = files.attach("", "cover.png", COVER, "image/png");
        files.uploadPending();
        ada.push("a cover");
        KeptCopy kept = ada.keep(dir.resolve("library.xmi"));
        ada.close();

        EmfWorkspaceProject again = workspace("ada").resume(PROJECT, metamodel, kept).project();

        assertFalse(again.dirty());
        assertEquals(List.of(cover), again.files().list(""));
    }

    @Test void aCopyKeptAfterTheNodeWasRemovedHasNone() {
        EmfWorkspaceProject ada = workspace("ada").share(PROJECT, seed(), metamodel, "seed");
        BlobService files = new BlobService(ada.files(), blobs);
        Attachment cover = files.attach("", "cover.png", COVER, "image/png");
        ada.keepWithPending(dir.resolve("library.xmi"));
        files.remove(cover);
        KeptCopy kept = ada.keepWithPending(dir.resolve("library.xmi"));
        ada.close();

        EmfWorkspaceProject again = workspace("ada").resume(PROJECT, metamodel, kept).project();

        assertEquals(List.of(), again.files().list(""), "the earlier copy's nodes are not read for the later one");
    }

    @Test void revertDropsAnUncommittedFileNode() {
        EmfWorkspaceProject ada = workspace("ada").share(PROJECT, seed(), metamodel, "seed");
        new BlobService(ada.files(), blobs).attach("", "cover.png", COVER, "image/png");

        ada.revert();

        assertEquals(List.of(), ada.files().list(""));
        assertFalse(ada.dirty());
    }

    @Test void thereAreNoFoldersOnlyTheRoot() {
        EmfWorkspaceProject ada = workspace("ada").share(PROJECT, seed(), metamodel, "seed");
        BlobService files = new BlobService(ada.files(), blobs);

        assertThrows(IllegalArgumentException.class, () -> files.attach("covers", "cover.png", COVER, "image/png"));
        assertFalse(ada.dirty());
    }

    private EmfWorkspace workspace(String clientId) {
        return EmfWorkspace.of(InProcessServerConnection.of(service), clientId, Clock.systemUTC());
    }

    private static EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/file-nodes");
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
}
