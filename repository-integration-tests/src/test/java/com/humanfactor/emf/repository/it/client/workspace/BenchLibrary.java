package com.humanfactor.emf.repository.it.client.workspace;

import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import java.util.Locale;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;

/**
 * The synthetic library the workspace benchmarks share: one {@code Library} holding {@code n} one-attribute
 * {@code Book}s, ids {@code b0}…, in one Model node, as the workbench shares a model. Shared so that two
 * benchmarks reporting on "the 100,000-book model" are reporting on the same one.
 */
final class BenchLibrary {

    static final EPackage LIBRARY;
    static final EClass LIBRARY_CLASS;
    static final EClass BOOK;
    static final EAttribute TITLE;
    static final EReference BOOKS;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        LIBRARY = f.createEPackage();
        LIBRARY.setName("lib");
        LIBRARY.setNsURI("http://example.org/staging-bench/library");
        LIBRARY.setNsPrefix("lib");
        BOOK = f.createEClass();
        BOOK.setName("Book");
        TITLE = f.createEAttribute();
        TITLE.setName("title");
        TITLE.setEType(EcorePackage.Literals.ESTRING);
        BOOK.getEStructuralFeatures().add(TITLE);
        LIBRARY_CLASS = f.createEClass();
        LIBRARY_CLASS.setName("Library");
        BOOKS = f.createEReference();
        BOOKS.setName("books");
        BOOKS.setEType(BOOK);
        BOOKS.setContainment(true);
        BOOKS.setUpperBound(-1);
        LIBRARY_CLASS.getEStructuralFeatures().add(BOOKS);
        LIBRARY.getEClassifiers().add(BOOK);
        LIBRARY.getEClassifiers().add(LIBRARY_CLASS);
    }

    private BenchLibrary() {
    }

    /** A library of {@code books} books in one Model node, shared as the workbench shares one. */
    static Project seed(int books) {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(LIBRARY).createResource(URI.createURI("seed.xmi"));
        EObject library = EcoreUtil.create(LIBRARY_CLASS);
        resource.setID(library, "lib");
        resource.getContents().add(library);
        @SuppressWarnings("unchecked")
        EList<EObject> list = (EList<EObject>) library.eGet(BOOKS);
        for (int i = 0; i < books; i++) {
            EObject book = EcoreUtil.create(BOOK);
            book.eSet(TITLE, "title of b" + i);
            list.add(book);
            resource.setID(book, "b" + i);
        }
        return mapper.toStructuredProject(resource, "Library", LIBRARY.getNsURI());
    }

    static int count(Project project) {
        int n = 0;
        for (ModelElementId ignored : project.elementIds()) {
            n++;
        }
        return n;
    }

    static long ms(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    /** "median [min-max] ms (n)". */
    static String stat(List<Long> samples) {
        return stat(samples, "ms");
    }

    /** "median [min-max] unit (n)". */
    static String stat(List<Long> samples, String unit) {
        long[] sorted = samples.stream().mapToLong(Long::longValue).sorted().toArray();
        long median = sorted[sorted.length / 2];
        return String.format(Locale.ROOT, "%d%s [%d-%d] n=%d", median, unit, sorted[0], sorted[sorted.length - 1],
                sorted.length);
    }
}
