package org.eclipse.emf.examples.extlibrary;

import org.eclipse.emf.ecore.EPackage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The vendored, type-safe Extended Library model is usable standalone (no OSGi, no Eclipse runtime): its
 * {@link EXTLibraryPackage} self-registers, its {@link EXTLibraryFactory} creates typed instances, and the rich
 * features the Golden-Paths sample will demonstrate — the {@code eOpposite}, the unsettable enum — behave as EMF
 * intends. This is the enabling fact the sample rests on: register the package, edit with typed classes.
 */
class ExtendedLibraryModelSmokeTest {

    @Test void packageSelfRegistersUnderItsNsUri() {
        EPackage pkg = EXTLibraryPackage.eINSTANCE; // dereferencing eINSTANCE runs init() and self-registers
        assertSame(pkg, EPackage.Registry.INSTANCE.getEPackage(EXTLibraryPackage.eNS_URI));
    }

    @Test void factoryCreatesTypedInstancesAndMaintainsTheOpposite() {
        EXTLibraryFactory f = EXTLibraryFactory.eINSTANCE;
        Library library = f.createLibrary();
        Writer writer = f.createWriter();
        writer.setName("Herbert");
        Book book = f.createBook();
        book.setTitle("Dune");

        library.getWriters().add(writer);
        library.getBooks().add(book);
        book.setAuthor(writer);                 // Book.author ↔ Writer.books eOpposite

        assertEquals("Dune", book.getTitle());
        assertTrue(writer.getBooks().contains(book), "setAuthor maintains the Writer.books opposite");
        assertSame(writer, book.getAuthor());
    }

    @Test void bookCategoryIsAnUnsettableEnum() {
        Book book = EXTLibraryFactory.eINSTANCE.createBook();
        assertFalse(book.isSetCategory(), "category starts unset");

        book.setCategory(BookCategory.SCIENCE_FICTION_LITERAL);
        assertTrue(book.isSetCategory());
        assertEquals(BookCategory.SCIENCE_FICTION_LITERAL, book.getCategory());

        book.unsetCategory();
        assertFalse(book.isSetCategory(), "unsettable: the tri-state clears back to unset");
    }
}
