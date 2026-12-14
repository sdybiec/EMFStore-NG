package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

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
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The EMF-notification-driven recorder (spec §5.2): live EMF edits become operations. */
class NotificationChangeRecorderTest {

    private final EmfModelMapper mapper = new EmfModelMapper();

    private EPackage library;
    private EClass bookClass;
    private EClass authorClass;
    private EStructuralFeature title;
    private EStructuralFeature name;
    private EStructuralFeature authors; // containment, many
    private EStructuralFeature editor;  // single cross-reference
    private EStructuralFeature note;    // transient: not stored

    private XMIResource resource;
    private ProjectSpace ps;

    @BeforeEach
    void setUp() {
        library = buildMetamodel();
        ResourceSet rs = mapper.newResourceSet(library);
        resource = (XMIResource) rs.createResource(URI.createURI("live.xmi"));
        ps = new ProjectSpace("p", new InMemoryProject());
        new NotificationChangeRecorder(resource).install(ps);
    }

    private EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/lib2");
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
        EAttribute nt = f.createEAttribute();
        nt.setName("note");
        nt.setEType(EcorePackage.Literals.ESTRING);
        nt.setTransient(true);
        bookClass.getEStructuralFeatures().add(nt);

        lib.getEClassifiers().add(bookClass);
        lib.getEClassifiers().add(authorClass);

        this.title = bt;
        this.name = an;
        this.authors = au;
        this.editor = ed;
        this.note = nt;
        return lib;
    }

    @SuppressWarnings("unchecked")
    @Test
    void liveEmfEditsAreRecordedAndReplayToTheSameState() {
        // Edit a real EMF model while the recorder listens...
        EObject book = EcoreUtil.create(bookClass);
        resource.getContents().add(book);          // -> Create(book)
        book.eSet(title, "EMF");                    // -> AttributeOperation(title)

        EObject author = EcoreUtil.create(authorClass);
        author.eSet(name, "Ed");                    // silent (author not yet observed)
        ((List<EObject>) book.eGet(authors)).add(author); // -> Create(author) + MultiRef add
        book.eSet(editor, author);                  // -> SingleReferenceOperation(editor)

        List<AbstractOperation> ops = ps.pendingOperations();
        assertInstanceOf(CreateDeleteOperation.class, ops.get(0));
        assertInstanceOf(AttributeOperation.class, ops.get(1));
        assertTrue(ops.stream().anyMatch(o -> o instanceof MultiReferenceOperation m && m.isAdd()));
        assertTrue(ops.stream().anyMatch(o -> o instanceof SingleReferenceOperation));

        // ...and replaying the recorded operations reproduces exactly the mapped EMF state.
        Project replayed = new InMemoryProject();
        for (AbstractOperation op : ops) {
            op.apply(replayed);
        }
        assertEquals(mapper.toProject(resource), replayed);
    }

    @Test
    void recordedAttributeCarriesOldAndNewValue() {
        EObject book = EcoreUtil.create(bookClass);
        resource.getContents().add(book);
        book.eSet(title, "v1");
        book.eSet(title, "v2");

        List<AbstractOperation> attrs = ps.pendingOperations().stream()
                .filter(o -> o instanceof AttributeOperation).toList();
        AttributeOperation first = (AttributeOperation) attrs.get(0);
        AttributeOperation second = (AttributeOperation) attrs.get(1);
        assertEquals(null, first.oldValue());
        assertEquals("v1", first.newValue());
        assertEquals("v1", second.oldValue());
        assertEquals("v2", second.newValue());
    }

    /**
     * A transient feature is not stored, as {@link EmfModelMapper} leaves it out, so a change to it is no operation, as
     * EMF's own change recorder ignores it. A derived value an application notifies about is one: recording it made a
     * later merge write it back, which EMF refuses for one that can't be changed.
     */
    @Test
    void aChangeToATransientFeatureIsNotRecorded() {
        EObject book = EcoreUtil.create(bookClass);
        resource.getContents().add(book);
        int before = ps.pendingOperations().size();

        book.eSet(note, "scratch");

        assertEquals(before, ps.pendingOperations().size());
        Project replayed = new InMemoryProject();
        for (AbstractOperation op : ps.pendingOperations()) {
            op.apply(replayed);
        }
        assertEquals(mapper.toProject(resource), replayed);
    }

    /** A live element's attributes are what is stored: a transient one is left out, and writing one does nothing. */
    @Test
    void aLiveElementLeavesTransientAttributesOut() {
        EObject book = EcoreUtil.create(bookClass);
        resource.getContents().add(book);
        book.eSet(title, "EMF");
        book.eSet(note, "scratch");
        EmfModelElement live = new EmfModelElement(book, new EmfProject(resource, library));

        assertEquals(java.util.Map.of("title", "EMF"), live.attributes());
        live.setAttribute("note", null);
        assertEquals("scratch", book.eGet(note));
    }
}
