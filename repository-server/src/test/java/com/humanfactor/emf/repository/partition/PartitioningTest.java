package com.humanfactor.emf.repository.partition;

import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PartitioningTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId ch1 = ModelElementId.fromString("ch1");
    private final ModelElementId ch2 = ModelElementId.fromString("ch2");
    private final ModelElementId sec = ModelElementId.fromString("sec");

    /** book --chapters(fragmenting)--> ch1, ch2 ; ch1 --sections(containment)--> sec */
    private InMemoryProject library() {
        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(book, "Book");
        b.references("chapters").add(ch1);
        b.references("chapters").add(ch2);
        p.addElement(b);
        ModelElement c1 = ModelElement.create(ch1, "Chapter");
        c1.references("sections").add(sec);
        p.addElement(c1);
        p.addElement(ModelElement.create(ch2, "Chapter"));
        p.addElement(ModelElement.create(sec, "Section"));
        return p;
    }

    @Test
    void noPartitioningYieldsOnePartition() {
        List<Partition> parts = new NoPartitioningStrategy().partition(library());
        assertEquals(1, parts.size());
        assertEquals(4, parts.get(0).members().size());
    }

    @Test
    void fragmentingFeatureSplitsAtChapters() {
        ContainmentFragmentingStrategy strategy = new ContainmentFragmentingStrategy(
                ContainmentPolicy.of(Set.of("sections")), Set.of("chapters"));
        List<Partition> parts = strategy.partition(library());

        // three partitions: {book}, {ch1, sec}, {ch2}
        assertEquals(3, parts.size());
        Partition bookPart = find(parts, book);
        Partition ch1Part = find(parts, ch1);
        Partition ch2Part = find(parts, ch2);
        assertEquals(Set.of(book), bookPart.members());
        assertEquals(Set.of(ch1, sec), ch1Part.members());
        assertEquals(Set.of(ch2), ch2Part.members());
    }

    /**
     * A name that is both containment and fragmenting is traversed as fragmenting. A metamodel-derived policy
     * always produces that overlap — only a containment reference may fragment at all — so the rule has to hold
     * in the strategy rather than in whatever the caller remembered to subtract first. Traversing it as
     * containment would pull each fragment target into its parent's partition as well, and the partitions would
     * no longer be disjoint.
     */
    @Test
    void afeatureThatIsBothContainmentAndFragmentingSplits() {
        ContainmentFragmentingStrategy strategy = new ContainmentFragmentingStrategy(
                ContainmentPolicy.of(Set.of("sections", "chapters")), Set.of("chapters"));
        List<Partition> parts = strategy.partition(library());

        String why = "a fragmenting name was traversed as containment, so its target is in its parent's "
                + "partition as well and the partitions overlap";
        assertEquals(3, parts.size(), why);
        assertEquals(Set.of(book), find(parts, book).members(), why);
        assertEquals(Set.of(ch1, sec), find(parts, ch1).members(), why);
        assertEquals(Set.of(ch2), find(parts, ch2).members(), why);
    }

    /**
     * A library holds its borrowed books through the {@code borrowedBooks} member of its {@code books} feature map,
     * and an EMF-derived policy declares the member. The strategy used to read references alone, so every book was a
     * partition of its own while the integrity checks and the delete cascade said the library owned it. A
     * cross-reference member of the same group stays a cross-reference.
     */
    @Test
    void aFeatureMapsContainmentMemberHoldsItsElementInItsPartition() {
        ModelElementId lib = ModelElementId.fromString("lib");
        ModelElementId borrowed = ModelElementId.fromString("borrowed");
        ModelElementId featured = ModelElementId.fromString("featured");
        InMemoryProject p = new InMemoryProject();
        ModelElement library = ModelElement.create(lib, "Library");
        library.featureMap("books").add(FeatureMapEntry.ref("borrowedBooks", borrowed));
        library.featureMap("books").add(FeatureMapEntry.ref("featuredBooks", featured));
        p.addElement(library);
        p.addElement(ModelElement.create(borrowed, "Book"));
        p.addElement(ModelElement.create(featured, "Book"));

        List<Partition> parts = new ContainmentFragmentingStrategy(
                ContainmentPolicy.of(Set.of("Library.borrowedBooks")), Set.of()).partition(p);
        assertEquals(Set.of(lib, borrowed), find(parts, lib).members(), "the borrowed book is the library's");
        assertEquals(Set.of(featured), find(parts, featured).members(), "the featured one is only referenced");

        List<Partition> cut = new ContainmentFragmentingStrategy(
                ContainmentPolicy.of(Set.of("Library.borrowedBooks")), Set.of("borrowedBooks")).partition(p);
        assertEquals(Set.of(lib), find(cut, lib).members(), "a fragmenting member cuts, as a reference does");
        assertEquals(Set.of(borrowed), find(cut, borrowed).members());
    }

    /** A keyed map's element-valued entries are containment too, when the policy says so. */
    @Test
    void aKeyedMapsContainedValuesAreInItsOwnersPartition() {
        ModelElementId shelf = ModelElementId.fromString("shelf");
        ModelElementId held = ModelElementId.fromString("held");
        InMemoryProject p = new InMemoryProject();
        ModelElement owner = ModelElement.create(shelf, "Shelf");
        owner.mapValues("byIsbn").put("isbn-1", MapValue.ref(held));
        p.addElement(owner);
        p.addElement(ModelElement.create(held, "Book"));

        List<Partition> parts = new ContainmentFragmentingStrategy(
                ContainmentPolicy.of(Set.of("byIsbn")), Set.of()).partition(p);
        assertEquals(Set.of(shelf, held), find(parts, shelf).members());
    }

    /** The neutral policy declares nothing, so nothing is owned and every element is its own root. */
    @Test
    void theDefaultPolicyLeavesTheProjectFlat() {
        List<Partition> parts =
                new ContainmentFragmentingStrategy(ContainmentPolicy.defaults(), Set.of()).partition(library());

        assertEquals(4, parts.size());
        for (Partition partition : parts) {
            assertEquals(1, partition.members().size(), "expected a singleton partition at " + partition.root());
        }
    }

    private Partition find(List<Partition> parts, ModelElementId root) {
        return parts.stream().filter(p -> p.root().equals(root)).findFirst().orElseThrow();
    }
}
