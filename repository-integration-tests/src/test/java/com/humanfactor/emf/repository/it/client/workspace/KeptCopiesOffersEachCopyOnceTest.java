package com.humanfactor.emf.repository.it.client.workspace;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspaceProject;
import com.humanfactor.emf.repository.clientkit.emf.workspace.KeptCopies;
import com.humanfactor.emf.repository.clientkit.emf.workspace.KeptCopy;
import com.humanfactor.emf.repository.clientkit.emf.workspace.Resumed;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.progress.WorkCounter;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.VersionId;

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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link KeptCopies} keeps what {@link EmfWorkspaceProject#keep} returns between sessions, and offers each copy to
 * one launch (Sonoteca D-1020, D-1022, harvested into Vellum).
 *
 * <p>{@link AHandleResumesFromWhatItKeptTest} holds the handle's half: that a resumed handle is at head, asked for
 * nothing whole, and records nothing it read. This holds the store's half, which is about order: the record is
 * deleted before a keep and written last, and taken as it is read, so that a copy is never paired with the wrong
 * version and a crash costs one slow launch and nothing else.
 */
class KeptCopiesOffersEachCopyOnceTest {

    private static final String PROJECT = "library";
    private static final ModelElementId BOOK = ModelElementId.fromString("b0");

    @TempDir
    Path dir;

    private EPackage metamodel;
    private RepositoryService service;
    private final AtomicInteger wholeCheckouts = new AtomicInteger();

    @BeforeEach
    void setUp() {
        metamodel = buildMetamodel();
        service = new RepositoryService(new InMemoryPersistenceProvider());
    }

    @Test
    void nothingKeptIsNothingOffered() {
        assertEquals(Optional.empty(), KeptCopies.in(dir.resolve("kept")).take(PROJECT));
    }

    @Test
    void aCleanCloseKeepsACopyThatTheNextLaunchResumesFromWithoutACheckout() {
        KeptCopies kept = KeptCopies.in(dir.resolve("kept"));
        EmfWorkspaceProject first = workspace("ada").share(PROJECT, seed("A"), metamodel, "seed");
        assertEquals(Optional.empty(), kept.keep(first), "kept, so no reason");
        first.close();
        wholeCheckouts.set(0);

        KeptCopy copy = kept.take(PROJECT).orElseThrow();
        Resumed resumed = workspace("ada").resume(PROJECT, metamodel, copy);

        assertTrue(resumed.fromTheKeptCopy(), () -> "fell back: " + resumed.fullCheckoutBecause());
        assertEquals(0, wholeCheckouts.get(), "the launch asked the server for nothing whole");
        assertEquals("A", titleOf(resumed.project()));
        assertTrue(copy.lineage() != null && copy.lineage().contains("|"), "the record carries the lineage");
    }

    @Test
    void aCopyIsOfferedToOneLaunchSoASessionThatNeverClosesLeavesNothing() {
        KeptCopies kept = KeptCopies.in(dir.resolve("kept"));
        EmfWorkspaceProject first = workspace("ada").share(PROJECT, seed("A"), metamodel, "seed");
        kept.keep(first);
        first.close();

        assertTrue(kept.take(PROJECT).isPresent());
        assertEquals(Optional.empty(), kept.take(PROJECT),
                "taken once: a launch that then crashes leaves the next one a checkout, not a stale copy");
    }

    @Test
    void aHandleWithWorkNeverCommittedKeepsNothingAndSaysWhy() {
        KeptCopies kept = KeptCopies.in(dir.resolve("kept"));
        EmfWorkspaceProject first = workspace("ada").share(PROJECT, seed("A"), metamodel, "seed");
        retitle(first, "edited, never pushed");

        Optional<String> because = kept.keep(first);

        assertTrue(because.orElse("").contains("never committed"), because.toString());
        assertEquals(Optional.empty(), kept.take(PROJECT));
    }

    @Test
    void aKeepThatFailsHalfWayLeavesNoRecordOfTheCopyBeforeIt() throws Exception {
        KeptCopies kept = KeptCopies.in(dir.resolve("kept"));
        EmfWorkspaceProject first = workspace("ada").share(PROJECT, seed("A"), metamodel, "seed");
        assertEquals(Optional.empty(), kept.keep(first), "a first copy, kept");
        retitle(first, "B");
        first.push("retitled");
        // The next copy cannot be written where it goes, so the keep fails after the record was taken away.
        Files.delete(dir.resolve("kept").resolve(PROJECT + ".xmi"));
        Files.createDirectory(dir.resolve("kept").resolve(PROJECT + ".xmi"));

        Optional<String> because = kept.keep(first);

        assertTrue(because.isPresent(), "the failure is a reason, not a thrown close");
        assertEquals(Optional.empty(), kept.take(PROJECT),
                "and the first copy's record went before the write, so it cannot be paired with the wrong copy");
        assertFalse(Files.exists(dir.resolve("kept").resolve(PROJECT + ".version.part")), "and no partial record");
    }

    @Test
    void aRecordFromBeforeLineagesWereKeptIsOfferedWithoutOneAndResumedAsACheckout() throws Exception {
        KeptCopies kept = KeptCopies.in(dir.resolve("kept"));
        EmfWorkspaceProject first = workspace("ada").share(PROJECT, seed("A"), metamodel, "seed");
        kept.keep(first);
        first.close();
        Path record = dir.resolve("kept").resolve(PROJECT + ".version");
        String version = Files.readAllLines(record, StandardCharsets.UTF_8).get(0);
        Files.writeString(record, version + "\n", StandardCharsets.UTF_8);

        KeptCopy copy = kept.take(PROJECT).orElseThrow();
        Resumed resumed = workspace("ada").resume(PROJECT, metamodel, copy);

        assertNull(copy.lineage());
        assertFalse(resumed.fromTheKeptCopy(), "a copy that cannot be told from another history's is not used");
        assertTrue(resumed.fullCheckoutBecause().orElse("").contains("history"),
                resumed.fullCheckoutBecause().toString());
    }

    @Test
    void aRecordWithNoVersionIsNoCopy() throws Exception {
        Files.createDirectories(dir.resolve("kept"));
        Files.writeString(dir.resolve("kept").resolve(PROJECT + ".version"), "\n", StandardCharsets.UTF_8);

        assertEquals(Optional.empty(), KeptCopies.in(dir.resolve("kept")).take(PROJECT));
    }

    @Test
    void aProjectIdThatIsNotAFileNameHasNoCopy() {
        KeptCopies kept = KeptCopies.in(dir.resolve("kept"));

        assertThrows(IllegalArgumentException.class, () -> kept.take("../elsewhere"));
        assertThrows(IllegalArgumentException.class, () -> kept.take("a/b"));
    }

    // ---- fixtures, as AHandleResumesFromWhatItKeptTest has them ---------------------------------------------

    private EmfWorkspace workspace(String clientId) {
        ServerConnection inner = InProcessServerConnection.of(service);
        return EmfWorkspace.of(new ServerConnection() {
            @Override public RepositoryEndpoint endpoint() {
                return inner.endpoint();
            }

            @Override public CheckoutResult checkout(String projectId) {
                wholeCheckouts.incrementAndGet();
                return inner.checkout(projectId);
            }

            @Override public CheckoutResult checkout(String projectId, WorkCounter counter) {
                wholeCheckouts.incrementAndGet();
                return inner.checkout(projectId, counter);
            }

            @Override public CheckoutResult checkoutVersion(String projectId, VersionId version) {
                wholeCheckouts.incrementAndGet();
                return inner.checkoutVersion(projectId, version);
            }

            @Override public VersionId share(String projectId, Project initial, LogMessage log) {
                return inner.share(projectId, initial, log);
            }
        }, clientId, Clock.systemUTC());
    }

    private static EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/kept-copies");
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
            book.eSet(book.eClass().getEStructuralFeature("title"), to);
        });
    }

    private static String titleOf(EmfWorkspaceProject p) {
        EObject book = p.eObject("b0");
        return (String) book.eGet(book.eClass().getEStructuralFeature("title"));
    }
}
