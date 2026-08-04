package com.humanfactor.emf.repository.example;

import com.humanfactor.emf.repository.emf.EmfModelMapper;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The tutorial's Gutenberg library fixture: loaders for the {@code library220} metamodel and the
 * vendored {@code gutenberg.library} instance, plus a {@code main} that (re)builds that instance with
 * <em>real</em> data — author names, book titles, birth/death years, and {@code BookCategory} values —
 * extracted from the uploaded {@code .library} file and re-shaped into the curated {@code library220}
 * schema (books as plain containment under the library, no feature-map / external Person).
 */
public final class GutenbergLibrary {

    /** Loads the {@code library220} metamodel from the test resources and registers it. */
    public static EPackage metamodel(EmfModelMapper mapper, ResourceSet rs) throws Exception {
        URI ecoreUri = URI.createFileURI(resource("/models/library220.ecore").toString());
        return mapper.loadMetamodel(rs, ecoreUri).get(0);
    }

    /** Loads the vendored {@code gutenberg.library} instance (call {@link #metamodel} on {@code rs} first). */
    public static XMIResource load(EmfModelMapper mapper, ResourceSet rs) throws Exception {
        return mapper.loadXmi(rs, URI.createURI("gutenberg.library"), resource("/models/gutenberg.library"));
    }

    private static Path resource(String path) throws Exception {
        return Path.of(GutenbergLibrary.class.getResource(path).toURI()).toAbsolutePath();
    }

    // ---- re-vendor real data from the uploaded file ----------------------------

    private record RawWriter(String firstName, String lastName, int birthYear, int deathYear) {}

    private record RawBook(String title, int pages, String category, int authorIndex) {}

    /** {@code args[0]} = uploaded .library path; {@code args[1]} = max books (default: all). */
    public static void main(String[] args) throws Exception {
        Path upload = Path.of(args[0]);
        int sample = args.length > 1 ? Integer.parseInt(args[1]) : Integer.MAX_VALUE;

        List<RawWriter> writers = new ArrayList<>();
        List<RawBook> books = new ArrayList<>();
        XMLInputFactory factory = XMLInputFactory.newInstance();
        try (InputStream in = Files.newInputStream(upload)) {
            XMLStreamReader r = factory.createXMLStreamReader(in);
            while (r.hasNext()) {
                if (r.next() != XMLStreamConstants.START_ELEMENT) {
                    continue;
                }
                switch (r.getLocalName()) {
                    case "writers" -> writers.add(new RawWriter(attr(r, "firstName"), attr(r, "lastName"),
                            intAttr(r, "birthYear"), intAttr(r, "deathYear")));
                    case "borrowedBooks", "returnedBooks" -> books.add(new RawBook(attr(r, "title"),
                            intAttr(r, "pages"), attr(r, "category"), refIndex(attr(r, "author"))));
                    default -> { /* patrons and the Library root: ignored for the curated model */ }
                }
            }
        }

        // Build the curated library220 model from the first `sample` books and the writers they cite.
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet();
        EPackage pkg = metamodel(mapper, rs);
        EClass libraryClass = eClass(pkg, "Library");
        EClass writerClass = eClass(pkg, "Writer");
        EClass bookClass = eClass(pkg, "Book");
        EEnum bookCategory = (EEnum) pkg.getEClassifier("BookCategory");

        XMIResource out = (XMIResource) rs.createResource(URI.createFileURI(
                Path.of("src/test/resources/models/gutenberg.library").toAbsolutePath().toString()));
        EObject library = EcoreUtil.create(libraryClass);
        out.setID(library, "library");
        set(library, "name", "Project Gutenberg eBook Library");
        out.getContents().add(library);

        EList<EObject> libWriters = list(library, "writers");
        EList<EObject> libBooks = list(library, "books");

        // Emit every writer up front, indexed by original position so book authors resolve by index.
        List<EObject> writerObjs = new ArrayList<>(writers.size());
        for (int i = 0; i < writers.size(); i++) {
            RawWriter w = writers.get(i);
            EObject eo = EcoreUtil.create(writerClass);
            out.setID(eo, "w" + i);
            set(eo, "firstName", w.firstName());
            set(eo, "lastName", w.lastName());
            setInt(eo, "birthYear", w.birthYear());
            setInt(eo, "deathYear", w.deathYear());
            libWriters.add(eo);
            writerObjs.add(eo);
        }

        // Emit every book (up to `sample`), linking each to its author when the reference resolves.
        int emitted = 0;
        for (int i = 0; i < books.size() && emitted < sample; i++) {
            RawBook b = books.get(i);
            if (b.title() == null) {
                continue;
            }
            EObject book = EcoreUtil.create(bookClass);
            out.setID(book, "b" + emitted);
            set(book, "title", b.title());
            setInt(book, "pages", b.pages());
            if (b.category() != null && bookCategory.getEEnumLiteral(b.category()) != null) {
                set(book, "category", bookCategory.getEEnumLiteral(b.category()).getInstance());
            }
            if (b.authorIndex() >= 0 && b.authorIndex() < writerObjs.size()) {
                book.eSet(bookClass.getEStructuralFeature("author"), writerObjs.get(b.authorIndex())); // opposite fills writer.books
            }
            libBooks.add(book);
            emitted++;
        }
        out.save(Map.of(XMIResource.OPTION_ENCODING, "UTF-8"));
        System.out.printf("wrote gutenberg.library: %d books, %d writers%n", emitted, writerObjs.size());
    }

    private static String attr(XMLStreamReader r, String name) {
        return r.getAttributeValue(null, name);
    }

    private static int intAttr(XMLStreamReader r, String name) {
        String v = attr(r, name);
        try {
            return v == null ? 0 : Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int refIndex(String href) { // "//@writers.7" -> 7
        if (href == null) {
            return -1;
        }
        int dot = href.lastIndexOf('.');
        try {
            return dot < 0 ? -1 : Integer.parseInt(href.substring(dot + 1).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static EClass eClass(EPackage pkg, String name) {
        return (EClass) pkg.getEClassifier(name);
    }

    private static void set(EObject eo, String feature, Object value) {
        if (value != null) {
            eo.eSet(feature(eo, feature), value);
        }
    }

    private static void setInt(EObject eo, String feature, int value) {
        eo.eSet(feature(eo, feature), value);
    }

    @SuppressWarnings("unchecked")
    private static EList<EObject> list(EObject eo, String feature) {
        return (EList<EObject>) eo.eGet(feature(eo, feature));
    }

    private static EStructuralFeature feature(EObject eo, String name) {
        return eo.eClass().getEStructuralFeature(name);
    }

    private GutenbergLibrary() {
    }
}
