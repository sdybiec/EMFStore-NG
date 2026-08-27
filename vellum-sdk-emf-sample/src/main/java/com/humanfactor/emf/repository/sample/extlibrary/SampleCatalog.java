package com.humanfactor.emf.repository.sample.extlibrary;

import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.ModelElementId;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;

/**
 * The deterministic Extended Library model both follower tours are built on: one {@code Library} holding {@code n}
 * {@code Book}s, four {@code Writer}s, containment and a bidirectional author reference. Ids are fixed
 * ({@code lib}, {@code w0..w3}, {@code b0..b(n-1)}), so a tour can name an element in a transcript and a test can
 * assert on the same one.
 *
 * <p>Shared rather than copied because {@link ReadOnlyFollowerTour} and {@link ProjectionTour} make claims about the
 * <em>same</em> model — "a commit costs one operation against 205 elements" and "the projection applied one
 * operation instead of rebuilding 205" are the same measurement seen from two sides, and two builders that drifted
 * apart would quietly stop being comparable.
 */
final class SampleCatalog {

    /** The book both tours edit and read back. */
    static final ModelElementId FEATURED = ModelElementId.fromString("b0");

    /** Its title as seeded, before any tour retitles it. */
    static final String FEATURED_TITLE = "The Litigators";

    private final EPackage extlib;
    private final EClass libraryClass;
    private final EClass bookClass;
    private final EClass writerClass;

    private SampleCatalog(EPackage extlib) {
        this.extlib = extlib;
        this.libraryClass = (EClass) extlib.getEClassifier("Library");
        this.bookClass = (EClass) extlib.getEClassifier("Book");
        this.writerClass = (EClass) extlib.getEClassifier("Writer");
    }

    /**
     * Builds a catalog of {@code books} books, plus a library and four writers — so the element count is
     * {@code books + 5}.
     */
    static XMIResource build(EmfModelMapper mapper, EPackage extlib, int books) {
        return new SampleCatalog(extlib).seed(mapper, books);
    }

    private XMIResource seed(EmfModelMapper mapper, int books) {
        ResourceSet rs = mapper.newResourceSet(extlib);
        XMIResource seed = (XMIResource) rs.createResource(URI.createURI("library-catalog.xmi"));

        EObject library = create(seed, "lib", libraryClass);
        library.eSet(feature(libraryClass, "name"), "Metropolitan Central Library");
        seed.getContents().add(library);

        EObject[] writers = new EObject[4];
        for (int w = 0; w < writers.length; w++) {
            writers[w] = create(seed, "w" + w, writerClass);
            writers[w].eSet(feature(writerClass, "firstName"), "Writer");
            writers[w].eSet(feature(writerClass, "lastName"), "Number" + w);
            seed.getContents().add(writers[w]);
        }

        addBook(library, seed, "b0", FEATURED_TITLE, 380, writers[0]);
        for (int b = 1; b < books; b++) {
            addBook(library, seed, "b" + b, "Catalog Title " + b, 120 + (b % 400), writers[b % writers.length]);
        }
        return seed;
    }

    private void addBook(EObject library, XMIResource resource, String id, String title, int pages, EObject author) {
        EObject book = create(resource, id, bookClass);
        book.eSet(feature(bookClass, "title"), title);
        book.eSet(feature(bookClass, "pages"), pages);
        elements(library, "stock").add(book);           // containment
        book.eSet(feature(bookClass, "author"), author); // bidirectional single ref
    }

    private EObject create(XMIResource resource, String id, EClass type) {
        EObject o = EcoreUtil.create(type);
        resource.setID(o, id);
        return o;
    }

    private EStructuralFeature feature(EClass type, String name) {
        EStructuralFeature f = type.getEStructuralFeature(name);
        if (f == null) {
            throw new IllegalStateException("no feature " + name + " on " + type.getName());
        }
        return f;
    }

    @SuppressWarnings("unchecked")
    private EList<EObject> elements(EObject owner, String featureName) {
        return (EList<EObject>) owner.eGet(feature(owner.eClass(), featureName));
    }
}
