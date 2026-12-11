package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.emf.EcoreConformance;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.validate.UnstoredFeatureWrites;
import com.humanfactor.emf.repository.validation.ConformancePolicy;
import java.time.Instant;
import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.emf.examples.extlibrary.Writer;
import org.junit.jupiter.api.Test;

/**
 * A client that edits the plain model — the browser, the command line — writes to a feature the metamodel derives,
 * and a workbench replica of the same project, which holds the generated model, takes the update.
 *
 * <p>The property: <b>the server refuses the write, or every replica ends up equal to head.</b> Either is a correct
 * system. What is not is a server that accepts the write and a workbench that applies it through generated code
 * which does something else — {@code Writer.setName} splits the name into first and last, {@code Library.writers} is
 * a view of the {@code people} feature map, {@code Library.books} a view of {@code stock} — leaving the workbench
 * holding a model no other client has.
 *
 * <p>Written before deciding whether the conformance schema needs a "can this feature be written" fact (ADR 0021:
 * a field enters only with a rule that reads it and a test that fails without it). The server is at its strictest —
 * the metamodel uploaded, every writer's commit refused on a violation — so a pass here cannot be the policy's
 * leniency.
 *
 * <p><b>All three failed before the refusal</b> (design ledger, 2026-12-11). {@code Writer.name}: head stored
 * {@code name} beside the untouched first and last names, and the workbench's generated setter split it into new ones.
 * {@code writers}: head held a plain {@code writers} reference the workbench filed under {@code people}. {@code books}:
 * removing a book from the derived view changed nothing on the plain model, where the view is not stored, and emptied
 * {@code stock} on the workbench, where it is a view of it.
 *
 * <p><b>Decided: refuse, on every governed project</b> ({@link UnstoredFeatureWrites}). So each case now asserts the
 * refusal itself, under the refusing policy and under the default one, which records other violations and accepts
 * the commit — and that nothing reached head or the workbench.
 */
class AWriteToADerivedFeatureKeepsReplicasEqualTest {

    private static final String PROJECT = "derived";
    private static final LogMessage LOG = new LogMessage("test", Instant.EPOCH, "seed");
    private static final ModelElementId LIB = ModelElementId.fromString("lib");
    private static final ModelElementId W0 = ModelElementId.fromString("w0");
    private static final ModelElementId B0 = ModelElementId.fromString("b0");

    private final EmfModelMapper mapper = new EmfModelMapper();

    @Test
    void aWriteToTheDerivedWriterName() {
        writeThenCompare(List.of(new AttributeOperation(W0, "name", "Isaac Asimov", "Ada Lovelace")));
    }

    @Test
    void aWriterAddedThroughTheDerivedWritersView() {
        ModelElementId w1 = ModelElementId.fromString("w1");
        writeThenCompare(List.of(
                new CreateDeleteOperation(ModelElement.create(w1, "Writer"), false),
                new AttributeOperation(w1, "firstName", null, "Ursula"), // required: without them the server
                new AttributeOperation(w1, "lastName", null, "Le Guin"), // refuses for a reason this is not about
                new MultiReferenceOperation(LIB, "writers", true, 0, List.of(w1))));
    }

    @Test
    void aBookRemovedFromTheDerivedBooksView() {
        writeThenCompare(List.of(new MultiReferenceOperation(LIB, "books", false, 0, List.of(B0))));
    }

    /** {@link #writeOnce} under the refusing policy and under the default, which only records other violations. */
    private void writeThenCompare(List<AbstractOperation> ops) {
        writeOnce(ops, ConformancePolicy.REJECT_EVERY_WRITER);
        writeOnce(ops, null);
    }

    /** The plain-model client commits {@code ops}, which must be refused; then the workbench updates and equals head. */
    private void writeOnce(List<AbstractOperation> ops, ConformancePolicy policy) {
        RepositoryService unconfigured = new RepositoryService(new InMemoryPersistenceProvider())
                .withConformanceFactory(new EcoreConformance());
        RepositoryService server = policy == null ? unconfigured : unconfigured.withConformancePolicy(policy);
        server.share(PROJECT, seed(), LOG, EXTLibraryPackage.eNS_URI);
        server.uploadMetamodel(PROJECT, EmfMetamodels.toEcoreBundle(EXTLibraryPackage.eINSTANCE));
        String before = ProjectDigest.of(server.checkout(PROJECT).project());

        CheckoutResult forWorkbench = server.checkout(PROJECT);
        ResourceSet resources = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = mapper.toResource(forWorkbench.project(), EXTLibraryPackage.eINSTANCE, resources,
                URI.createURI("workbench.xmi"));
        ProjectSpace workbench = new ProjectSpace(PROJECT, new EmfProject(resource, EXTLibraryPackage.eINSTANCE),
                forWorkbench.version());

        CheckoutResult forBrowser = server.checkout(PROJECT);
        ProjectSpace browser = new ProjectSpace(PROJECT, forBrowser.project(), forBrowser.version());
        for (AbstractOperation op : ops) {
            op.apply(browser.project());
            browser.record(op);
        }
        String which = policy == null ? "the default policy" : "the refusing policy";
        // Asked first, the dry run says what the commit will meet: refused, whatever the policy.
        com.humanfactor.emf.repository.validate.ConformanceDryRun dryRun = server.dryRunConformance(PROJECT, "trunk",
                forBrowser.version(), new com.humanfactor.emf.repository.change.ChangePackage(ops, LOG), "browser");
        assertTrue(dryRun.enforced() && dryRun.violations().stream().anyMatch(v -> UnstoredFeatureWrites.CODE.equals(v.code())),
                () -> "under " + which + " the dry run did not report the refusal: " + dryRun);
        ValidationException refused = assertThrows(ValidationException.class,
                () -> new SynchronizationController(server, browser)
                        .commit(new LogMessage("browser", Instant.EPOCH, "edit")),
                () -> "under " + which + " the server accepted a write to a feature the class does not store");
        assertTrue(refused.getMessage().contains(UnstoredFeatureWrites.CODE), refused::getMessage);

        new SynchronizationController(server, workbench).update(new PreferLocalPolicy());
        Project head = server.checkout(PROJECT).project();
        assertEquals(before, ProjectDigest.of(head), "a refused commit changed head");
        assertEquals(ProjectDigest.of(head), ProjectDigest.of(workbench.project().copy()),
                "the workbench replica does not equal head");
    }

    /** The golden-paths tour's seed: a library, one writer, one book in stock. */
    private Project seed() {
        ResourceSet rs = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource res = (XMIResource) rs.createResource(URI.createURI("seed.xmi"));
        EXTLibraryFactory f = EXTLibraryFactory.eINSTANCE;
        Library library = f.createLibrary();
        library.setName("Metropolitan Central Library");
        Writer writer = f.createWriter();
        writer.setName("Isaac Asimov");
        Book book = f.createBook();
        book.setTitle("Foundation");
        book.setAuthor(writer);
        library.getWriters().add(writer);
        library.getStock().add(book);
        res.getContents().add(library);
        res.setID(library, "lib");
        res.setID(writer, "w0");
        res.setID(book, "b0");
        return mapper.toProject(res);
    }
}
