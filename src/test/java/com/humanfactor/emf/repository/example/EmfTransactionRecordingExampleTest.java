package com.humanfactor.emf.repository.example;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.emf.EmfModelMapper;
import com.humanfactor.emf.repository.emf.TransactionalChangeRecorder;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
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
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * Worked example: a {@link TransactionalChangeRecorder} driven by an EMF Transaction editing domain, so each
 * committed transaction becomes one composite in the project space — the high-volume recording path.
 *
 * <p><b>Why a stand-in domain.</b> {@code org.eclipse.emf.transaction} is a provided/opt-in dependency (like
 * EMF itself) and is not on this JDK-only, offline build's classpath — pulling it in would drag the
 * {@code org.eclipse.core.runtime}/OSGi runtime with it, against the Eclipse-free-core posture. So
 * {@link TxDomain} below reproduces EMF Transaction's <em>observable contract</em> exactly: edits run inside a
 * write transaction accumulate the notifications they fire, a <b>commit</b> delivers that batch to registered
 * post-commit listeners, and a <b>rollback</b> reverses the edits and delivers nothing. Against the real
 * library the harness is deleted and the wiring is the same four lines shown in
 * {@link TransactionalChangeRecorder} — the recorder and the listener glue here are byte-for-byte what you
 * write over a {@code TransactionalEditingDomain}:
 *
 * <pre>{@code
 *   domain.addResourceSetListener(new ResourceSetListenerImpl() {
 *       @Override public void resourceSetChanged(ResourceSetChangeEvent event) {
 *           recorder.recordTransaction(event.getNotifications());
 *       }
 *   });
 * }</pre>
 */
class EmfTransactionRecordingExampleTest {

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
    private TxDomain domain;

    @BeforeEach
    void setUp() {
        EPackage library = buildMetamodel();
        ResourceSet rs = mapper.newResourceSet(library);
        resource = (XMIResource) rs.createResource(URI.createURI("live.xmi"));
        ps = new ProjectSpace("gutenberg", new InMemoryProject());

        recorder = new TransactionalChangeRecorder(resource);
        recorder.install(ps);

        // The wiring: a post-commit listener feeds each transaction's notification batch to the recorder —
        // exactly what ResourceSetListener.resourceSetChanged(event) does with event.getNotifications().
        domain = new TxDomain(resource);
        domain.addResourceSetListener(recorder::recordTransaction);
    }

    @Test
    @SuppressWarnings("unchecked")
    void eachCommittedTransactionBecomesOneComposite() {
        // Transaction 1: create a book, title it, give it an author and an editor.
        domain.commit(() -> {
            EObject book = EcoreUtil.create(bookClass);
            resource.getContents().add(book);
            book.eSet(title, "Frankenstein");
            EObject author = EcoreUtil.create(authorClass);
            author.eSet(name, "Mary Shelley");
            ((List<EObject>) book.eGet(authors)).add(author);
            book.eSet(editor, author);
        });
        // Transaction 2: retitle the (now pre-existing) book.
        domain.commit(() -> book().eSet(title, "Frankenstein; or, The Modern Prometheus"));

        assertEquals(2, ps.pendingOperations().size(), "one composite/op recorded per committed transaction");

        // The recorded operations replay to exactly the mapped EMF state.
        Project replayed = new InMemoryProject();
        for (AbstractOperation op : ps.pendingOperations()) {
            op.apply(replayed);
        }
        assertEquals(mapper.toProject(resource), replayed);
    }

    @Test
    void intraTransactionChurnIsNettedAway() {
        // A book created and retitled repeatedly in one transaction records as one create with the final title —
        // the high-arrival-rate win: five sets cost one operation, one durable write.
        domain.commit(() -> {
            EObject book = EcoreUtil.create(bookClass);
            resource.getContents().add(book);
            for (String t : new String[] {"draft", "v2", "v3", "v4", "Moby-Dick"}) {
                book.eSet(title, t);
            }
        });

        assertEquals(1, ps.pendingOperations().size());
        CreateDeleteOperation create = assertInstanceOf(CreateDeleteOperation.class, ps.pendingOperations().get(0));
        assertEquals("Moby-Dick", create.elements().get(0).getAttribute("title"));
    }

    @Test
    void aRolledBackTransactionRecordsNothing() {
        domain.commit(() -> {
            EObject book = EcoreUtil.create(bookClass);
            resource.getContents().add(book);
            book.eSet(title, "Kept");
        });
        int recorded = ps.pendingOperations().size();

        // A transaction that rolls back leaves neither a recorded operation nor a model change.
        domain.rollback(() -> book().eSet(title, "Discarded"));

        assertEquals(recorded, ps.pendingOperations().size(), "rolled-back work is never recorded");
        assertEquals("Kept", book().eGet(title), "and the model is restored");
    }

    private EObject book() {
        return resource.getContents().get(0);
    }

    // ---- a faithful stand-in for EMF Transaction's TransactionalEditingDomain ---------------------------------

    /**
     * Reproduces the slice of EMF Transaction this recorder integrates against: a write transaction accumulates
     * the notifications its edits fire; committing delivers that batch to post-commit listeners; rolling back
     * reverses the edits and delivers nothing. Not a general transaction manager — just enough to wire and
     * exercise the recorder as the real domain would.
     */
    static final class TxDomain {
        private final List<Notification> tx = new ArrayList<>();
        private final List<Consumer<List<Notification>>> postCommit = new ArrayList<>();

        TxDomain(XMIResource resource) {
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

        /** Stands in for {@code TransactionalEditingDomain.addResourceSetListener}. */
        void addResourceSetListener(Consumer<List<Notification>> listener) {
            postCommit.add(listener);
        }

        /** Run edits in a write transaction and commit — deliver the accumulated batch to listeners. */
        void commit(Runnable edits) {
            tx.clear();
            edits.run();
            List<Notification> batch = List.copyOf(tx);
            tx.clear();
            postCommit.forEach(l -> l.accept(batch)); // resourceSetChanged fires post-commit with the batch
        }

        /** Run edits then roll back — reverse them and deliver nothing (rolled-back work is never observed). */
        void rollback(Runnable edits) {
            tx.clear();
            edits.run();
            List<Notification> made = new ArrayList<>(tx);
            for (int i = made.size() - 1; i >= 0; i--) { // reverse newest-first
                Notification n = made.get(i);
                if (n.getNotifier() instanceof EObject owner && n.getFeature() instanceof EStructuralFeature f
                        && (n.getEventType() == Notification.SET || n.getEventType() == Notification.UNSET)) {
                    owner.eSet(f, n.getOldValue());
                }
            }
            tx.clear(); // no resourceSetChanged on rollback → the batch is never delivered
        }
    }

    // ---- metamodel -------------------------------------------------------------

    private EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/lib-txn-example");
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
