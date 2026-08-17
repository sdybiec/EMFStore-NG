package com.vellum.workbench.samples.extlibrary;

import java.util.Random;
import org.eclipse.emf.ecore.resource.Resource;

/**
 * The deterministic Extended Library data generator: builds a synthetic {@code Library} graph (books, writers,
 * borrowers, audio-visual items, periodicals, branches, employees) sized and seeded by {@link GeneratorParameters}.
 * It is the workbench home of the reference {@code LibraryTestDataGenerator} — refactored from a {@code main()} that
 * wrote XMI to a file into a service that populates an EMF {@link Resource}, so the deploy wizard can feed the graph
 * straight into {@code EmfModelMapper} and provision it as a Vellum project.
 *
 * <p><strong>Scaffold status.</strong> The engine below — the seeded {@link Random}, the name pools, and the even
 * category split — is the sample's deterministic core and is complete. {@link #populate(Resource)} is the one seam
 * that needs the generated model: it calls {@code EXTLibraryFactory.eINSTANCE}, which only exists once the
 * {@code org.eclipse.emf.examples.library} bundle is generated and committed. Until then it throws, and this bundle
 * carries no dependency on the generated model. Wiring it is a matter of filling in that single method against the
 * generated factory (and adding {@code Require-Bundle: org.eclipse.emf.examples.library} to the manifest).
 */
public final class ExtendedLibraryGenerator {

    // Name pools for synthetic people and titles. Kept small and reconciled with the reference
    // LibraryTestDataGenerator's pools when populate() is wired; determinism comes from the seed, not the pool size.
    private static final String[] FIRST_NAMES = {
            "Ada", "Ben", "Cai", "Dara", "Evan", "Fay", "Gil", "Hana", "Ivan", "Jo",
            "Kira", "Leo", "Mona", "Nils", "Ola", "Pia", "Quinn", "Rhea", "Sten", "Uma"
    };
    private static final String[] LAST_NAMES = {
            "Ash", "Brook", "Crane", "Dale", "East", "Frost", "Glen", "Hart", "Ives", "Kerr",
            "Lyon", "Mead", "North", "Oak", "Pike", "Reed", "Stone", "Thorn", "Vale", "Wren"
    };
    private static final String[] TITLE_WORDS = {
            "Shadow", "River", "Engine", "Garden", "Signal", "Harbor", "Cipher", "Meadow",
            "Lantern", "Circuit", "Voyage", "Ledger", "Comet", "Anchor", "Prairie", "Fable"
    };

    private final GeneratorParameters parameters;
    private final Random random;

    public ExtendedLibraryGenerator(GeneratorParameters parameters) {
        this.parameters = parameters;
        this.random = new Random(parameters.seed());
    }

    public GeneratorParameters parameters() {
        return parameters;
    }

    /**
     * Populate {@code resource} with a freshly-generated Extended Library graph: one main {@code Library} root
     * (plus {@link GeneratorParameters#branches()} contained branch libraries), stocked and cross-linked per the
     * parameters. Deterministic for a given {@link GeneratorParameters#seed()}.
     *
     * @throws UnsupportedOperationException until the generated {@code org.eclipse.emf.examples.library} model is on
     *     the classpath — see the scaffold note in this class's Javadoc.
     */
    public void populate(Resource resource) {
        // TODO(extlibrary): wire against the generated model once org.eclipse.emf.examples.library is committed.
        //   EXTLibraryFactory f = EXTLibraryFactory.eINSTANCE;
        //   Library main = f.createLibrary();                       resource.getContents().add(main);
        //   List<Writer> writers  = createWriters(f, main);         // parameters.writers()
        //   createBooks(f, main, writers);                          // parameters.books(), even BookCategory split
        //   List<Borrower> borrowers = createBorrowers(f, main);    // parameters.borrowers()
        //   createVideoCassettes(f, main);                          // parameters.videoCassettes(), random cast
        //   createMagazines(f, main);                               // parameters.magazines()
        //   createBooksOnTape(f, main, writers);                    // parameters.booksOnTape(), author + reader
        //   if (parameters.employees()) createEmployees(f, main);   // manager hierarchy
        //   createBranches(f, main);                                // parameters.branches(), branches<->parentBranch
        //   assignBorrowedItems(main, borrowers);                   // Lendable.borrowers <-> Borrower.borrowed
        // The seeded `random` and the name pools above drive every choice, so the output is reproducible.
        throw new UnsupportedOperationException(
                "Extended Library generation is wired once the generated org.eclipse.emf.examples.library model is "
                        + "available. This is the scaffold; populate() is the model-production seam.");
    }
}
