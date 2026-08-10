package com.humanfactor.emf.repository.it.emf;

import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A deterministic generator for a "Project Gutenberg" instance of the Extended Library metamodel
 * ({@code models/library.ecore}). It stands in for the real gutenberg {@code .xmi} that lives in the
 * sibling Cambium project (not reachable from this repo): same metamodel shape — a {@code Library}
 * containing {@code Writer}s, {@code Book}s (each with an {@code author} and {@code borrowers}), and
 * {@code Borrower}s with cross-references and containment — but generated at a chosen size so a
 * benchmark can sweep model scale instead of being pinned to one file. Fully deterministic (no random,
 * no clock), with stable XMI ids, so runs are reproducible.
 *
 * <p>Run {@code main} to write a fixed sample to {@code src/test/resources/models/gutenberg.xmi}.
 */
public final class GutenbergModel {

    private static final String[] CATEGORIES = {"Mystery", "ScienceFiction", "Biography", "Reference"};

    /** Builds a library of {@code bookCount} books (writers ≈ books/20, borrowers ≈ books/10). */
    public static XMIResource generate(EPackage pkg, ResourceSet resourceSet, URI uri, int bookCount) {
        XMIResource resource = (XMIResource) resourceSet.createResource(uri);
        EClass libraryClass = eClass(pkg, "Library");
        EClass writerClass = eClass(pkg, "Writer");
        EClass bookClass = eClass(pkg, "Book");
        EClass borrowerClass = eClass(pkg, "Borrower");

        EObject library = EcoreUtil.create(libraryClass);
        resource.setID(library, "library");
        set(library, "name", "Project Gutenberg");
        resource.getContents().add(library);

        int writerCount = Math.max(1, bookCount / 20);
        int borrowerCount = Math.max(1, bookCount / 10);

        List<EObject> writers = new ArrayList<>(writerCount);
        EList<EObject> libWriters = list(library, "writers");
        for (int i = 0; i < writerCount; i++) {
            EObject writer = EcoreUtil.create(writerClass);
            resource.setID(writer, "w" + i);
            set(writer, "firstName", "Writer" + i);
            set(writer, "lastName", "Author" + i);
            writers.add(writer);
            libWriters.add(writer);
        }

        List<EObject> borrowers = new ArrayList<>(borrowerCount);
        EList<EObject> libBorrowers = list(library, "borrowers");
        for (int i = 0; i < borrowerCount; i++) {
            EObject borrower = EcoreUtil.create(borrowerClass);
            resource.setID(borrower, "r" + i);
            set(borrower, "firstName", "Reader" + i);
            set(borrower, "lastName", "Member" + i);
            borrowers.add(borrower);
            libBorrowers.add(borrower);
        }

        EList<EObject> libBooks = list(library, "books");
        for (int i = 0; i < bookCount; i++) {
            EObject book = EcoreUtil.create(bookClass);
            resource.setID(book, "b" + i);
            set(book, "title", "Book " + i);
            set(book, "pages", 100 + (i % 900));
            set(book, "category", CATEGORIES[i % CATEGORIES.length]);
            set(book, "author", writers.get(i % writerCount)); // opposite wires writer.books
            libBooks.add(book);
            EList<EObject> bookBorrowers = list(book, "borrowers"); // opposite wires borrower.borrowed
            bookBorrowers.add(borrowers.get(i % borrowerCount));
            if (borrowerCount > 1) {
                bookBorrowers.add(borrowers.get((i * 7 + 1) % borrowerCount));
            }
        }
        return resource;
    }

    private static EClass eClass(EPackage pkg, String name) {
        return (EClass) pkg.getEClassifier(name);
    }

    private static void set(EObject eo, String feature, Object value) {
        eo.eSet(feature(eo, feature), value);
    }

    @SuppressWarnings("unchecked")
    private static EList<EObject> list(EObject eo, String feature) {
        return (EList<EObject>) eo.eGet(feature(eo, feature));
    }

    private static EStructuralFeature feature(EObject eo, String name) {
        EStructuralFeature feature = eo.eClass().getEStructuralFeature(name);
        if (feature == null) {
            throw new IllegalStateException("no feature '" + name + "' on " + eo.eClass().getName());
        }
        return feature;
    }

    /** Writes a fixed sample to {@code src/test/resources/models/gutenberg.xmi}. */
    public static void main(String[] args) throws Exception {
        int books = args.length > 0 ? Integer.parseInt(args[0]) : 500;
        Path ecore = Path.of("src/test/resources/models/library.ecore");
        Path out = Path.of("src/test/resources/models/gutenberg.xmi");
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet();
        EPackage pkg = mapper.loadMetamodel(rs, URI.createFileURI(ecore.toAbsolutePath().toString())).get(0);
        XMIResource resource = generate(pkg, rs, URI.createFileURI(out.toAbsolutePath().toString()), books);
        resource.save(Map.of(XMIResource.OPTION_ENCODING, "UTF-8"));
        System.out.println("wrote " + out + " (" + books + " books)");
    }

    private GutenbergModel() {
    }
}
