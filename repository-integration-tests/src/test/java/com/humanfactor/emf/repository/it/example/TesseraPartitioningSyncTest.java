package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.partition.Partition;
import com.humanfactor.emf.repository.tessera.FragmentationPolicy;
import com.humanfactor.emf.repository.tessera.TesseraPartitioningStrategy;

import org.eclipse.emf.ecore.EPackage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's large-model partitioning story (spec §14.4): the Gutenberg library is split into disjoint
 * containment <b>fragments</b> through <b>Tessera</b>, so a big model need not be loaded whole. A
 * {@link TesseraPartitioningStrategy} scans the metamodel's containment references and asks a
 * {@link FragmentationPolicy} which of them are <em>fragmenting</em> — an element placed through a
 * fragmenting feature becomes the root of its own partition; the rest of the containment tree holds a
 * partition together. Only containment references may fragment.
 *
 * <p>The same library partitions differently depending on the policy: fragment on the book features and each
 * book is its own fragment (the library skeleton — writers and patrons — is one); fragment on {@code patrons}
 * and each person splits off instead. With nothing fragmenting, the whole model is a single partition, so
 * small models are unaffected.
 */
class TesseraPartitioningSyncTest {

    private final ModelElementId library = ModelElementId.fromString("library");
    private final ModelElementId writer0 = ModelElementId.fromString("w0");
    private final ModelElementId writer1 = ModelElementId.fromString("w1");
    private final ModelElementId book0 = ModelElementId.fromString("b0");
    private final ModelElementId book1 = ModelElementId.fromString("b1");
    private final ModelElementId patron0 = ModelElementId.fromString("p0");
    private final ModelElementId patron1 = ModelElementId.fromString("p1");

    private EPackage pkg;

    @BeforeEach
    void loadMetamodel() throws Exception {
        EmfModelMapper mapper = new EmfModelMapper();
        pkg = GutenbergLibrary.metamodel(mapper, mapper.newResourceSet()); // library220 containment shape
    }

    @Test
    void nothingFragmentsSoTheWholeLibraryIsOnePartition() {
        List<Partition> partitions = new TesseraPartitioningStrategy(reference -> false, pkg).partition(library());

        assertEquals(1, partitions.size());
        assertEquals(Set.of(library, writer0, writer1, book0, book1, patron0, patron1),
                partitions.get(0).members()); // held together by containment
    }

    @Test
    void fragmentingOnBooksPutsEachBookInItsOwnPartition() {
        // The book collection is the bulk of a real library; fragment it so each book loads on its own.
        FragmentationPolicy onBooks = reference ->
                reference.getName().equals("borrowedBooks") || reference.getName().equals("returnedBooks");
        List<Partition> partitions = new TesseraPartitioningStrategy(onBooks, pkg).partition(library());

        assertEquals(3, partitions.size()); // the library skeleton + one partition per book
        // The skeleton keeps the library, its writers, and its patrons — but not the books.
        assertEquals(Set.of(library, writer0, writer1, patron0, patron1), rooted(partitions, library).members());
        assertEquals(Set.of(book0), rooted(partitions, book0).members());
        assertEquals(Set.of(book1), rooted(partitions, book1).members());
    }

    @Test
    void fragmentingOnPatronsSplitsEachPersonOff() {
        List<Partition> partitions =
                new TesseraPartitioningStrategy(reference -> reference.getName().equals("patrons"), pkg)
                        .partition(library());

        assertEquals(3, partitions.size()); // the library-with-books core + one partition per patron
        Partition core = rooted(partitions, library);
        assertTrue(core.members().containsAll(Set.of(library, writer0, writer1, book0, book1))); // books stay in the core
        assertFalse(core.members().contains(patron0));                                            // patrons split off
        assertEquals(Set.of(patron0), rooted(partitions, patron0).members());
        assertEquals(Set.of(patron1), rooted(partitions, patron1).members());
    }

    // ---- helpers ---------------------------------------------------------------

    private static Partition rooted(List<Partition> partitions, ModelElementId root) {
        return partitions.stream().filter(p -> p.root().equals(root)).findFirst().orElseThrow();
    }

    /** A small library220 instance: two Grimms, a borrowed and a returned book, two patrons. */
    private Project library() {
        InMemoryProject project = new InMemoryProject();

        ModelElement lib = ModelElement.create(library, "Library");
        lib.setAttribute("name", "Demonstration Library");
        ModelElement jacob = writer(writer0, "Jacob", "Grimm");
        ModelElement wilhelm = writer(writer1, "Wilhelm", "Grimm");
        ModelElement borrowed = book(book0, "Grimms' Fairy Tales", writer0);
        ModelElement returned = book(book1, "German Legends", writer1);
        ModelElement sasha = person(patron0, "Sasha", "Titus");
        ModelElement wanda = person(patron1, "Wanda", "Datso");

        lib.references("writers").add(writer0);
        lib.references("writers").add(writer1);
        lib.references("borrowedBooks").add(book0);
        lib.references("returnedBooks").add(book1);
        lib.references("patrons").add(patron0);
        lib.references("patrons").add(patron1);

        for (ModelElement element : List.of(lib, jacob, wilhelm, borrowed, returned, sasha, wanda)) {
            project.addElement(element);
        }
        return project;
    }

    private ModelElement writer(ModelElementId id, String first, String last) {
        ModelElement w = ModelElement.create(id, "Writer");
        w.setAttribute("firstName", first);
        w.setAttribute("lastName", last);
        return w;
    }

    private ModelElement book(ModelElementId id, String title, ModelElementId author) {
        ModelElement b = ModelElement.create(id, "Book");
        b.setAttribute("title", title);
        b.references("author").add(author);
        return b;
    }

    private ModelElement person(ModelElementId id, String first, String last) {
        ModelElement p = ModelElement.create(id, "Person");
        p.setAttribute("firstName", first);
        p.setAttribute("lastName", last);
        return p;
    }
}
