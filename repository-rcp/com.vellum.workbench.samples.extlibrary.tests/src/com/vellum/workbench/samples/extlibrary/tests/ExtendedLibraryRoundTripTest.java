package com.vellum.workbench.samples.extlibrary.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.Project;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.BookCategory;
import org.eclipse.emf.examples.extlibrary.Borrower;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Employee;
import org.eclipse.emf.examples.extlibrary.Item;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.emf.examples.extlibrary.VideoCassette;
import org.eclipse.emf.examples.extlibrary.Writer;
import org.junit.Test;

/**
 * Round-trips a rich instance of the <em>generated</em> Extended Library model through the Vellum kit —
 * {@code EMF resource -> Project -> EMF resource} — and asserts both that the mapped {@code Project} is identical
 * across the round trip and that the rebuilt EMF model preserves the metamodel's hard features. This is the first
 * exercise of {@link EmfModelMapper} against real generated EMF code (generated {@code *Impl}s, {@code EFactory},
 * enum), and it deliberately covers the corners that stress the mapper:
 *
 * <ul>
 *   <li>the {@code Library} "people" <b>FeatureMap group</b> (writers / employees / borrowers), tasks #7–#11;</li>
 *   <li>the {@code Book.author}/{@code Writer.books} and {@code Lendable.borrowers}/{@code Borrower.borrowed}
 *       <b>eOpposites</b>, and the containment {@code Library.branches}/{@code parentBranch} opposite;</li>
 *   <li>the {@code BookCategory} <b>enum</b> (including an {@code unsettable} category left unset);</li>
 *   <li><b>cross-references</b> from a {@code VideoCassette} cast into contained {@code Person}s.</li>
 * </ul>
 *
 * <p>Runs headlessly (no workbench) — see the module pom's {@code useUIHarness=false}.
 */
public class ExtendedLibraryRoundTripTest {

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final EXTLibraryFactory factory = EXTLibraryFactory.eINSTANCE;

    @Test
    public void richInstanceRoundTripsIdenticallyThroughTheKit() {
        EXTLibraryPackage pkg = EXTLibraryPackage.eINSTANCE;
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("extlibrary.xmi"));
        buildRichLibrary(resource);

        Project original = mapper.toProject(resource);
        XMIResource rebuilt =
                mapper.toResource(original, pkg, mapper.newResourceSet(pkg), URI.createURI("rebuilt.xmi"));

        // 1. The mapped Project is identical after EMF -> Project -> EMF -> Project.
        assertEquals("the generated model round-trips identically through the kit",
                original, mapper.toProject(rebuilt));

        // 2. The rebuilt EMF model preserves the metamodel's hard features.
        Library lib = rootLibrary(rebuilt);
        assertEquals("Metropolitan Central Library", lib.getName());

        // people FeatureMap group: the three derived views + the underlying group.
        assertEquals(1, lib.getWriters().size());
        assertEquals(1, lib.getEmployees().size());
        assertEquals(1, lib.getBorrowers().size());
        assertEquals("the people group carries writers + employees + borrowers", 3, lib.getPeople().size());

        Writer writer = lib.getWriters().get(0);
        Borrower borrower = lib.getBorrowers().get(0);
        Book book = firstBook(lib);

        // Book.author <-> Writer.books eOpposite, and the BookCategory enum.
        assertSame("Book.author resolves back to the contained Writer", writer, book.getAuthor());
        assertTrue("the Writer.books eOpposite is restored", writer.getBooks().contains(book));
        assertEquals(BookCategory.SCIENCE_FICTION_LITERAL, book.getCategory());

        // Lendable.borrowers <-> Borrower.borrowed eOpposite.
        assertTrue("Borrower.borrowed holds the book", borrower.getBorrowed().contains(book));
        assertTrue("the Lendable.borrowers eOpposite is restored", book.getBorrowers().contains(borrower));

        // VideoCassette.cast cross-references into contained people (a Writer and an Employee).
        VideoCassette video = firstVideo(lib);
        assertEquals(2, video.getCast().size());
        assertTrue(video.getCast().contains(writer));
        assertTrue(video.getCast().contains(lib.getEmployees().get(0)));

        // Library.branches containment + parentBranch eOpposite.
        assertEquals(1, lib.getBranches().size());
        assertSame("the branch's parentBranch eOpposite points back to the main library",
                lib, lib.getBranches().get(0).getParentBranch());

        // The unsettable category on the second book was left unset and stays unset.
        assertTrue("an unset unsettable category round-trips as unset", !secondBook(lib).isSetCategory());
    }

    /** Builds a small library that touches every hard feature, with stable XMI ids for crisp identity. */
    private void buildRichLibrary(XMIResource resource) {
        Library main = factory.createLibrary();
        main.setName("Metropolitan Central Library");
        main.setAddress("100 Library Plaza");
        resource.setID(main, "main");
        resource.getContents().add(main);

        Writer writer = factory.createWriter();
        writer.setFirstName("Ada");
        writer.setLastName("Lovelace");
        resource.setID(writer, "w1");
        main.getWriters().add(writer); // people group

        Employee employee = factory.createEmployee();
        employee.setFirstName("Ed");
        employee.setLastName("Vale");
        resource.setID(employee, "e1");
        main.getEmployees().add(employee); // people group

        Borrower borrower = factory.createBorrower();
        borrower.setFirstName("Bo");
        borrower.setLastName("Reed");
        resource.setID(borrower, "b1");
        main.getBorrowers().add(borrower); // people group

        Book book = factory.createBook();
        book.setTitle("Quantum Dreams");
        book.setCategory(BookCategory.SCIENCE_FICTION_LITERAL);
        book.setPages(320);
        book.setCopies(3);
        resource.setID(book, "bk1");
        book.setAuthor(writer); // eOpposite -> writer.books
        main.getStock().add(book); // containment
        borrower.getBorrowed().add(book); // eOpposite -> book.borrowers

        Book plain = factory.createBook();
        plain.setTitle("Untitled"); // category left unset (unsettable) on purpose
        plain.setCopies(1);
        resource.setID(plain, "bk2");
        plain.setAuthor(writer);
        main.getStock().add(plain);

        VideoCassette video = factory.createVideoCassette();
        video.setTitle("The Documentary");
        video.setMinutesLength(90);
        video.setCopies(1);
        resource.setID(video, "v1");
        video.getCast().add(writer); // cross-references into contained people
        video.getCast().add(employee);
        main.getStock().add(video);

        Library branch = factory.createLibrary();
        branch.setName("Downtown Branch");
        resource.setID(branch, "br1");
        main.getBranches().add(branch); // containment + parentBranch eOpposite
    }

    private static Library rootLibrary(XMIResource resource) {
        for (Object root : resource.getContents()) {
            if (root instanceof Library library) {
                return library;
            }
        }
        throw new AssertionError("no Library root in the rebuilt resource");
    }

    private static Book firstBook(Library lib) {
        Book book = bookWithId(lib, "Quantum Dreams");
        assertNotNull(book);
        return book;
    }

    private static Book secondBook(Library lib) {
        Book book = bookWithId(lib, "Untitled");
        assertNotNull(book);
        return book;
    }

    private static Book bookWithId(Library lib, String title) {
        for (Item item : lib.getStock()) {
            if (item instanceof Book book && title.equals(book.getTitle())) {
                return book;
            }
        }
        return null;
    }

    private static VideoCassette firstVideo(Library lib) {
        for (Item item : lib.getStock()) {
            if (item instanceof VideoCassette video) {
                return video;
            }
        }
        throw new AssertionError("no VideoCassette in stock");
    }
}
