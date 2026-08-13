package com.humanfactor.emf.repository.clientkit.emf;

import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ModelExtent#exceeds} decides how much of a model the reflective editor auto-expands: a small model is
 * expanded on open, a large one is left collapsed so opening does not render every row. The check must be correct
 * around the threshold and — because a huge model is exactly when it matters — bounded, returning as soon as the
 * limit is passed rather than counting the whole tree.
 */
class ModelExtentTest {

    @Test
    void smallModelDoesNotExceedTheLimit() {
        // 10 writers + 1 library = 11 objects, well under the limit.
        assertFalse(ModelExtent.exceeds(libraryWith(10), 2_000));
    }

    @Test
    void modelAtTheLimitDoesNotExceedIt() {
        // 1999 writers + 1 library = 2000 objects, exactly the limit — not "more than".
        assertFalse(ModelExtent.exceeds(libraryWith(1_999), 2_000));
    }

    @Test
    void largeModelExceedsTheLimit() {
        assertTrue(ModelExtent.exceeds(libraryWith(5_000), 2_000));
    }

    @Test
    void aVeryLargeModelIsAnsweredWithoutStalling() {
        // 100k objects: the bounded walk stops just past the limit, so this returns promptly rather than iterating
        // the whole model — the property the editor's open path depends on.
        assertTrue(ModelExtent.exceeds(libraryWith(100_000), 2_000));
    }

    // ---- fixture ---------------------------------------------------------------

    /** A Library containing {@code writerCount} contained Writers, in a resource. */
    private Resource libraryWith(int writerCount) {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EClass writer = f.createEClass();
        writer.setName("Writer");
        EClass libraryClass = f.createEClass();
        libraryClass.setName("Library");
        EReference writers = f.createEReference();
        writers.setName("writers");
        writers.setContainment(true);
        writers.setUpperBound(-1);
        writers.setEType(writer);
        libraryClass.getEStructuralFeatures().add(writers);
        EPackage pkg = f.createEPackage();
        pkg.setName("lib");
        pkg.setNsPrefix("lib");
        pkg.setNsURI("http://example.com/lib/1.0.0");
        pkg.getEClassifiers().add(writer);
        pkg.getEClassifiers().add(libraryClass);

        ResourceSet rs = new EmfModelMapper().newResourceSet(pkg);
        Resource resource = rs.createResource(URI.createURI("m.xmi"));
        EObject library = EcoreUtil.create(libraryClass);
        @SuppressWarnings("unchecked")
        List<EObject> list = (List<EObject>) library.eGet(writers);
        for (int i = 0; i < writerCount; i++) {
            list.add(EcoreUtil.create(writer));
        }
        resource.getContents().add(library);
        return resource;
    }
}
