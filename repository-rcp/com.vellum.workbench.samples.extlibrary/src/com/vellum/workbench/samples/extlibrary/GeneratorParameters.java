package com.vellum.workbench.samples.extlibrary;

/**
 * The knobs the Extended Library data generator ({@link ExtendedLibraryGenerator}) is driven by — the parameters the
 * deploy wizard ({@link ExtendedLibraryWizardPage}) prompts for. Immutable and self-validating: the compact
 * constructor rejects nonsensical values so an invalid wizard state can never reach the generator.
 *
 * <p>The defaults ({@link #defaults()}) reproduce the reference {@code LibraryTestDataGenerator} exactly — 200 books
 * split evenly across the three {@code BookCategory} literals, 50 writers, 25 borrowers, 50 video cassettes, 50
 * magazines, 50 books-on-tape, 2 branches, employees populated, fixed seed {@code 42} — so a wizard "Finish" with
 * the fields untouched yields the same deterministic model the standalone generator produced.
 *
 * @param books         number of {@code Book}s to create, spread evenly over Mystery / ScienceFiction / Biography
 * @param writers       number of {@code Writer}s; every book is assigned an author drawn from this pool
 * @param borrowers     number of {@code Borrower}s; lendable items are handed out among them
 * @param videoCassettes number of {@code VideoCassette}s (each with a randomly-sized cast)
 * @param magazines     number of magazine {@code Periodical}s
 * @param booksOnTape   number of {@code BookOnTape}s (each with an author and a reader)
 * @param branches      number of branch {@code Library}s contained under the main library
 * @param employees     whether to populate {@code Employee}s (with a manager hierarchy)
 * @param seed          PRNG seed; a fixed seed makes the generated model byte-for-byte reproducible
 */
public record GeneratorParameters(
        int books,
        int writers,
        int borrowers,
        int videoCassettes,
        int magazines,
        int booksOnTape,
        int branches,
        boolean employees,
        long seed) {

    /** The reference {@code LibraryTestDataGenerator} configuration; the wizard opens pre-filled with these. */
    public static final long DEFAULT_SEED = 42L;

    public GeneratorParameters {
        requireNonNegative(books, "books");
        requireNonNegative(writers, "writers");
        requireNonNegative(borrowers, "borrowers");
        requireNonNegative(videoCassettes, "videoCassettes");
        requireNonNegative(magazines, "magazines");
        requireNonNegative(booksOnTape, "booksOnTape");
        requireNonNegative(branches, "branches");
        // A book must have an author (author is lowerBound=1), and a book-on-tape names an author too, so any book
        // or book-on-tape implies at least one writer to draw from.
        if ((books > 0 || booksOnTape > 0) && writers == 0) {
            throw new IllegalArgumentException("writers must be > 0 when books or booksOnTape are generated");
        }
    }

    /** The reference configuration: the same counts and seed the standalone {@code LibraryTestDataGenerator} used. */
    public static GeneratorParameters defaults() {
        return new GeneratorParameters(
                /* books */ 200,
                /* writers */ 50,
                /* borrowers */ 25,
                /* videoCassettes */ 50,
                /* magazines */ 50,
                /* booksOnTape */ 50,
                /* branches */ 2,
                /* employees */ true,
                /* seed */ DEFAULT_SEED);
    }

    /** Total item count the generator will place in the library's stock — for the wizard's summary line. */
    public int totalItems() {
        return books + videoCassettes + magazines + booksOnTape;
    }

    private static void requireNonNegative(int value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must be >= 0 (was " + value + ")");
        }
    }
}
