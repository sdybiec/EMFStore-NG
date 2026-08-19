package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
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

/**
 * Many-valued attribute support at the model boundary (spec §4.1). A {@code Book} with a {@code tags}
 * ({@code EString[*]}) and {@code ratings} ({@code EInt[*]}) many-valued attribute round-trips through
 * {@code toProject}/{@code toResource} and XMI (each carried as its ordered {@code attributeValues} list,
 * typed values preserved), and live EMF list edits are recorded as {@link MultiAttributeOperation}s.
 */
class EmfMultiAttributeMappingTest {

    private final EmfModelMapper mapper = new EmfModelMapper();

    private EPackage pkg;
    private EClass bookClass;
    private EAttribute tags;
    private EAttribute ratings;
    private EAttribute labels;

    @BeforeEach
    void setUp() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage p = f.createEPackage();
        p.setName("cat");
        p.setNsURI("http://example.org/cat-multiattr");
        p.setNsPrefix("cat");

        bookClass = f.createEClass();
        bookClass.setName("Book");
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        bookClass.getEStructuralFeatures().add(title);
        tags = f.createEAttribute();
        tags.setName("tags");
        tags.setEType(EcorePackage.Literals.ESTRING);
        tags.setUpperBound(-1);
        tags.setUnique(false); // a bag (Ecore's reflective isUnique default is true, so a bag must be explicit)
        bookClass.getEStructuralFeatures().add(tags);
        ratings = f.createEAttribute();
        ratings.setName("ratings");
        ratings.setEType(EcorePackage.Literals.EINT);
        ratings.setUpperBound(-1);
        bookClass.getEStructuralFeatures().add(ratings);
        labels = f.createEAttribute();
        labels.setName("labels");
        labels.setEType(EcorePackage.Literals.ESTRING);
        labels.setUpperBound(-1);
        labels.setUnique(true); // a unique multi-valued attribute (EDataTypeUniqueEList) — a set
        bookClass.getEStructuralFeatures().add(labels);

        p.getEClassifiers().add(bookClass);
        pkg = p;
    }

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    @SuppressWarnings("unchecked")
    @Test
    void manyValuedAttributesRoundTripThroughProjectAndBackToEmf() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("cat.xmi"));
        EObject book = EcoreUtil.create(bookClass);
        resource.setID(book, "b0");
        book.eSet(bookClass.getEStructuralFeature("title"), "Dune");
        resource.getContents().add(book);
        ((EList<String>) book.eGet(tags)).addAll(List.of("epic", "classic"));
        ((EList<Integer>) book.eGet(ratings)).addAll(List.of(4, 5));

        Project project = mapper.toProject(resource);
        ModelElement b = project.element(id("b0"));
        assertEquals(List.of("epic", "classic"), b.attributeValues("tags"), "order preserved");
        assertEquals(List.of(4, 5), b.attributeValues("ratings"));
        assertInstanceOf(Integer.class, b.attributeValues("ratings").get(0), "typed values, not strings");
        assertEquals("Dune", b.getAttribute("title"), "single attributes are unaffected");

        XMIResource rebuilt =
                mapper.toResource(project, pkg, mapper.newResourceSet(pkg), URI.createURI("rebuilt.xmi"));
        assertEquals(project, mapper.toProject(rebuilt), "the project round-trips identically");
    }

    @SuppressWarnings("unchecked")
    @Test
    void manyValuedAttributesSurviveAnXmiRoundTrip() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("cat.xmi"));
        EObject book = EcoreUtil.create(bookClass);
        resource.setID(book, "b0");
        resource.getContents().add(book);
        ((EList<String>) book.eGet(tags)).addAll(List.of("epic", "rare"));

        Project original = mapper.toProject(resource);
        String xmi = mapper.toXmi(resource);
        assertTrue(xmi.contains("epic"), "the values are serialized in the XMI");
        XMIResource reloaded = mapper.loadXmi(mapper.newResourceSet(pkg), URI.createURI("cat.xmi"), xmi);
        assertEquals(original, mapper.toProject(reloaded));
    }

    @SuppressWarnings("unchecked")
    @Test
    void liveMultiAttributeEditsAreRecordedAsMultiAttributeOperations() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("live.xmi"));
        ProjectSpace ps = new ProjectSpace("p", new InMemoryProject());
        new NotificationChangeRecorder(resource).install(ps);

        EObject book = EcoreUtil.create(bookClass);
        resource.getContents().add(book);                        // Create(book)
        EList<String> tagList = (EList<String>) book.eGet(tags);
        tagList.add("epic");                                     // MultiAttributeOperation add
        tagList.add("classic");                                  // MultiAttributeOperation add
        tagList.remove("epic");                                  // MultiAttributeOperation remove

        List<MultiAttributeOperation> ops = ps.pendingOperations().stream()
                .filter(o -> o instanceof MultiAttributeOperation).map(o -> (MultiAttributeOperation) o).toList();
        assertEquals(3, ops.size());
        assertTrue(ops.get(0).isAdd());
        assertEquals(List.of("epic"), ops.get(0).values());
        assertTrue(!ops.get(2).isAdd());
        assertEquals(List.of("epic"), ops.get(2).values());

        Project replayed = new InMemoryProject();
        for (AbstractOperation op : ps.pendingOperations()) {
            op.apply(replayed);
        }
        assertEquals(mapper.toProject(resource), replayed, "replaying every recorded op reproduces the model");
    }

    @SuppressWarnings("unchecked")
    @Test
    void theEAttributeUniquenessIsCarriedOntoTheRecordedOperation() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("uniq.xmi"));
        ProjectSpace ps = new ProjectSpace("p", new InMemoryProject());
        new NotificationChangeRecorder(resource).install(ps);

        EObject book = EcoreUtil.create(bookClass);
        resource.getContents().add(book);
        ((EList<String>) book.eGet(labels)).add("draft"); // a unique EAttribute — the op must carry unique=true
        ((EList<String>) book.eGet(tags)).add("epic");     // a non-unique EAttribute — unique=false (a bag)

        List<MultiAttributeOperation> ops = ps.pendingOperations().stream()
                .filter(o -> o instanceof MultiAttributeOperation).map(o -> (MultiAttributeOperation) o).toList();
        assertEquals(2, ops.size());
        assertTrue(ops.get(0).unique(), "the unique EAttribute 'labels' is recorded as a set — the merge set-unions it");
        assertTrue(!ops.get(1).unique(), "the non-unique EAttribute 'tags' is recorded as a bag");
    }
}
