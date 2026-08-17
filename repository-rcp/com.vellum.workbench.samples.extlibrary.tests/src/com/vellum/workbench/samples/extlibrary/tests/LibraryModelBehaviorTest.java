package com.vellum.workbench.samples.extlibrary.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.emf.examples.extlibrary.VideoCassette;
import org.eclipse.emf.examples.extlibrary.Writer;
import org.junit.Test;

/**
 * Pins the hand-written ({@code @generated NOT}) behavior the EMF generator cannot emit and that our headless codegen
 * would otherwise leave as stubs: {@code Writer.name} (derived/volatile/transient, computed from first/last name) and
 * the {@code Library.stock}/{@code books} subset pair (kept in sync). JMerge preserves these across regeneration.
 */
public class LibraryModelBehaviorTest {

    private final EXTLibraryFactory factory = EXTLibraryFactory.eINSTANCE;

    @Test
    public void writerNameDerivesFromFirstAndLast() {
        Writer writer = factory.createWriter();
        assertEquals("no name yet ⇒ empty string, not an exception", "", writer.getName());

        writer.setFirstName("Ada");
        writer.setLastName("Lovelace");
        assertEquals("Ada Lovelace", writer.getName());

        writer.setFirstName(null);
        assertEquals("last name alone", "Lovelace", writer.getName());
    }

    @Test
    public void writerSetNameSplitsBackIntoFirstAndLast() {
        Writer writer = factory.createWriter();

        writer.setName("Hopper, Grace"); // comma wins
        assertEquals("Hopper", writer.getFirstName());
        assertEquals("Grace", writer.getLastName());

        writer.setName("Alan Turing"); // else the first space
        assertEquals("Alan", writer.getFirstName());
        assertEquals("Turing", writer.getLastName());

        writer.setName("Mononym"); // neither ⇒ first name only
        assertEquals("Mononym", writer.getFirstName());
        assertNull(writer.getLastName());

        writer.setName(""); // empty ⇒ clears both
        assertNull(writer.getFirstName());
        assertNull(writer.getLastName());
    }

    @Test
    public void stockAndBooksStayInSync() {
        Library library = factory.createLibrary();
        Book book = factory.createBook();

        // A Book added to stock appears in the books subset, and vice versa.
        library.getStock().add(book);
        assertTrue("book added to stock is in books", library.getBooks().contains(book));

        library.getStock().remove(book);
        assertFalse("book removed from stock is out of books", library.getBooks().contains(book));

        library.getBooks().add(book);
        assertTrue("book added to books is in stock", library.getStock().contains(book));

        library.getBooks().remove(book);
        assertFalse("book removed from books is out of stock", library.getStock().contains(book));

        // A non-Book Item lives in stock only, never in the books subset.
        VideoCassette cassette = factory.createVideoCassette();
        library.getStock().add(cassette);
        assertTrue(library.getStock().contains(cassette));
        assertFalse("a non-Book item never enters the books subset", library.getBooks().contains(cassette));
    }
}
