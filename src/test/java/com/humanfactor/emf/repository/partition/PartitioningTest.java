package com.humanfactor.emf.repository.partition;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
                Set.of("sections"), Set.of("chapters"));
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

    private Partition find(List<Partition> parts, ModelElementId root) {
        return parts.stream().filter(p -> p.root().equals(root)).findFirst().orElseThrow();
    }
}
