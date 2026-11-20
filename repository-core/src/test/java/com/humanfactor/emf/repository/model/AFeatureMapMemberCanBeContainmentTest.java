package com.humanfactor.emf.repository.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.integrity.ContainmentAcyclicConstraint;
import com.humanfactor.emf.repository.integrity.IntegrityViolation;
import com.humanfactor.emf.repository.integrity.SingleContainerConstraint;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * <b>A feature-map entry is a containment edge when the policy declares its member, not only its group.</b>
 *
 * <p>EMF declares containment on a feature map's member ({@code Library.borrowedBooks}), and the group
 * ({@code Library.books}) is an attribute, so {@code EcoreContainmentPolicy} declares the member and never the group.
 * {@link ContainmentEdges} asked only about the group, and so saw no containment through any EMF feature map: a
 * library's borrowed books had no container, two libraries holding one book was clean, and the delete cascade left
 * the books behind. The library here is shaped like {@code library230}'s: a {@code books} group whose
 * {@code borrowedBooks} member contains and whose {@code featuredBooks} member is a cross-reference.
 */
class AFeatureMapMemberCanBeContainmentTest {

    private static final ModelElementId LIB = id("lib");
    private static final ModelElementId BOOK = id("b1");
    private static final ModelElementId OTHER = id("b2");

    /** As {@code EcoreContainmentPolicy} derives it: the member, per owning type. */
    private static final ContainmentPolicy AS_EMF_DECLARES = ContainmentPolicy.of(Set.of("Library.borrowedBooks"));

    private static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }

    private static InMemoryModelElement library(ModelElementId id, FeatureMapEntry... books) {
        InMemoryModelElement library = new InMemoryModelElement(id, "Library");
        library.featureMap("books").addAll(List.of(books));
        return library;
    }

    @Test
    void aContainmentMembersEntryIsAnEdgeHeldUnderItsGroup() {
        InMemoryModelElement library = library(LIB,
                FeatureMapEntry.ref("borrowedBooks", BOOK), FeatureMapEntry.ref("featuredBooks", OTHER));

        assertEquals(List.of(new ContainmentEdges.Edge(LIB, "books", BOOK, "feature-map entry")),
                ContainmentEdges.outgoing(library, AS_EMF_DECLARES),
                "the borrowed book is contained; the featured one is a cross-reference in the same group");
    }

    /** A policy written for a whole map still owns every entry in it, whatever member each came through. */
    @Test
    void aDeclaredGroupStillOwnsEveryEntry() {
        InMemoryModelElement library = library(LIB,
                FeatureMapEntry.ref("borrowedBooks", BOOK), FeatureMapEntry.ref("featuredBooks", OTHER));

        assertEquals(List.of(BOOK, OTHER), ContainmentEdges.outgoing(library, ContainmentPolicy.of(Set.of("books")))
                .stream().map(ContainmentEdges.Edge::child).toList());
        assertTrue(ContainmentEdges.outgoing(library, ContainmentPolicy.defaults()).isEmpty(),
                "with nothing declared there is no containment");
    }

    /** The integrity checks see through the member too: one book borrowed from two libraries is contained twice. */
    @Test
    void theIntegrityChecksSeeAMembersContainment() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(library(LIB, FeatureMapEntry.ref("borrowedBooks", BOOK)));
        project.addElement(library(id("lib2"), FeatureMapEntry.ref("borrowedBooks", BOOK)));
        project.addElement(new InMemoryModelElement(BOOK, "Book"));

        List<IntegrityViolation> twice = new SingleContainerConstraint(AS_EMF_DECLARES).check(project);
        assertEquals(1, twice.size(), "a book held by two libraries' feature maps: " + twice);

        InMemoryProject loop = new InMemoryProject();
        loop.addElement(library(LIB, FeatureMapEntry.ref("borrowedBooks", id("lib2"))));
        loop.addElement(library(id("lib2"), FeatureMapEntry.ref("borrowedBooks", LIB)));
        assertEquals(1, new ContainmentAcyclicConstraint(AS_EMF_DECLARES).check(loop).size(),
                "two libraries containing each other through a member is a cycle");
    }
}
