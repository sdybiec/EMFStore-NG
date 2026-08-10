package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EContentAdapter;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The transaction-boundary recorder (spec §5.4): a committed transaction's notifications become one composite
 * — one pending append, one durable write — producing the same operations {@link NotificationChangeRecorder}
 * would, just grouped per transaction. A collecting {@code EContentAdapter} stands in for EMF Transaction's
 * accumulation; {@link TransactionalChangeRecorder#recordTransaction} is fed the batch, exactly as a
 * {@code ResourceSetListener.resourceSetChanged} would feed {@code event.getNotifications()}.
 */
class TransactionalChangeRecorderTest {

    private final EmfModelMapper mapper = new EmfModelMapper();

    private EClass bookClass;
    private EClass authorClass;
    private EStructuralFeature title;
    private EStructuralFeature name;
    private EStructuralFeature authors; // containment, many
    private EStructuralFeature editor;  // single cross-reference

    private XMIResource resource;
    private ProjectSpace ps;
    private TransactionalChangeRecorder recorder;
    private final List<Notification> tx = new ArrayList<>(); // one accumulating "transaction"

    @BeforeEach
    void setUp() {
        EPackage library = buildMetamodel();
        ResourceSet rs = mapper.newResourceSet(library);
        resource = (XMIResource) rs.createResource(URI.createURI("live.xmi"));
        ps = new ProjectSpace("p", new InMemoryProject());
        recorder = new TransactionalChangeRecorder(resource);
        recorder.install(ps);
        // Stand in for a TransactionalEditingDomain: accumulate the transaction's notifications.
        resource.eAdapters().add(new EContentAdapter() {
            @Override
            public void notifyChanged(Notification n) {
                super.notifyChanged(n);
                if (!n.isTouch()) {
                    tx.add(n);
                }
            }
        });
    }

    /** Feed the accumulated batch through the recorder, as a post-commit listener would, then clear it. */
    private void commit() {
        recorder.recordTransaction(tx);
        tx.clear();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aTransactionBecomesOneCompositeThatReplaysToTheSameState() {
        EObject book = EcoreUtil.create(bookClass);
        resource.getContents().add(book);          // create(book)
        book.eSet(title, "EMF");                    // attr(title)
        EObject author = EcoreUtil.create(authorClass);
        author.eSet(name, "Ed");                    // silent (author not yet in the tree)
        ((List<EObject>) book.eGet(authors)).add(author); // create(author, with name) + multiRef add
        book.eSet(editor, author);                  // singleRef(editor)
        commit();

        List<AbstractOperation> pending = ps.pendingOperations();
        assertEquals(1, pending.size(), "one transaction records exactly one operation");
        CompositeOperation composite = assertInstanceOf(CompositeOperation.class, pending.get(0));
        assertInstanceOf(CreateDeleteOperation.class, composite.subOperations().get(0)); // same op sequence

        Project replayed = new InMemoryProject();
        pending.get(0).apply(replayed);
        assertEquals(mapper.toProject(resource), replayed); // ...and reproduces the mapped EMF state
    }

    @Test
    void aSingleChangeTransactionIsNotWrappedInaComposite() {
        EObject book = EcoreUtil.create(bookClass);
        resource.getContents().add(book);
        commit(); // transaction 1: create

        book.eSet(title, "T");
        commit(); // transaction 2: one attribute change

        List<AbstractOperation> pending = ps.pendingOperations();
        assertEquals(2, pending.size());
        assertInstanceOf(AttributeOperation.class, pending.get(1)); // lone op, not a singleton composite
    }

    @Test
    void anEmptyTransactionRecordsNothing() {
        recorder.recordTransaction(List.of());
        assertFalse(ps.hasPendingOperations());
    }

    @Test
    void createThenEditOneElementNetsToaSingleCreate() {
        // A book created and titled in one transaction is captured as one create carrying the final state —
        // the intra-transaction attribute edit is redundant with the create snapshot and dropped.
        EObject book = EcoreUtil.create(bookClass);
        resource.getContents().add(book);
        book.eSet(title, "T");
        book.eSet(title, "T"); // same value → touch, filtered
        commit();

        assertEquals(1, ps.pendingOperations().size());
        CreateDeleteOperation create = assertInstanceOf(CreateDeleteOperation.class, ps.pendingOperations().get(0));
        assertEquals("T", create.elements().get(0).getAttribute("title")); // final state, no separate attr op

        Project replayed = new InMemoryProject();
        ps.pendingOperations().get(0).apply(replayed);
        assertEquals(mapper.toProject(resource), replayed);
    }

    @Test
    void aSuspendedTransactionIsDropped() {
        EObject book = EcoreUtil.create(bookClass);
        resource.getContents().add(book);
        recorder.suspend();
        commit(); // applying a remote update — must not record
        assertFalse(ps.hasPendingOperations());

        recorder.resume();
        book.eSet(title, "after");
        commit();
        assertTrue(ps.hasPendingOperations());
    }

    @Test
    void coalescingMergesRepeatedEditsToaPreexistingElement() {
        EObject book = EcoreUtil.create(bookClass);
        resource.getContents().add(book);
        commit(); // transaction 1: create the book (title unset)

        recorder.coalescing();
        book.eSet(title, "v1");
        book.eSet(title, "v2");
        book.eSet(title, "v3"); // three sets to the now-pre-existing book, in one transaction
        commit();

        // The three sets coalesce to their net change: one attribute operation to the final value.
        AttributeOperation attr = assertInstanceOf(AttributeOperation.class, ps.pendingOperations().get(1));
        assertEquals("v3", attr.newValue());

        Project replayed = new InMemoryProject();
        for (AbstractOperation op : ps.pendingOperations()) {
            op.apply(replayed);
        }
        assertEquals(mapper.toProject(resource), replayed); // still reproduces the model
    }

    // ---- harness ---------------------------------------------------------------

    private EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/lib-tx");
        lib.setNsPrefix("lib");

        authorClass = f.createEClass();
        authorClass.setName("Author");
        EAttribute an = f.createEAttribute();
        an.setName("name");
        an.setEType(EcorePackage.Literals.ESTRING);
        authorClass.getEStructuralFeatures().add(an);

        bookClass = f.createEClass();
        bookClass.setName("Book");
        EAttribute bt = f.createEAttribute();
        bt.setName("title");
        bt.setEType(EcorePackage.Literals.ESTRING);
        bookClass.getEStructuralFeatures().add(bt);
        EReference au = f.createEReference();
        au.setName("authors");
        au.setEType(authorClass);
        au.setContainment(true);
        au.setUpperBound(-1);
        bookClass.getEStructuralFeatures().add(au);
        EReference ed = f.createEReference();
        ed.setName("editor");
        ed.setEType(authorClass);
        bookClass.getEStructuralFeatures().add(ed);

        lib.getEClassifiers().add(bookClass);
        lib.getEClassifiers().add(authorClass);

        this.title = bt;
        this.name = an;
        this.authors = au;
        this.editor = ed;
        return lib;
    }
}
