package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.integrity.ContainmentAcyclicConstraint;
import com.humanfactor.emf.repository.integrity.ReferentialIntegrityConstraint;
import com.humanfactor.emf.repository.integrity.SingleContainerConstraint;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ApiChangeRecorder#delete} takes the deleted element's contained subtree with it.
 *
 * <h2>The state this prevents, and why nothing could report it</h2>
 * Deleting a parent used to remove exactly that element, leaving its children in the project contained by
 * nothing. No single-state invariant can call that wrong: an element with no container is a <b>root</b>, and
 * roots are legal — {@code ContainmentAcyclicConstraint}'s javadoc says so explicitly, and
 * {@code ContainmentInvariantsTest.anElementLeftBehindByADeletedParentIsNotAViolation} pins it. So a beheaded
 * subtree was indistinguishable from a legitimate top-level element, and the only place the difference exists is
 * the moment of deletion. That is why this is a cascade at the recorder and not a constraint at the server.
 *
 * <h2>One operation, not a sequence of them</h2>
 * The whole closure travels in one {@link CreateDeleteOperation}. That is what keeps the delete reversible —
 * {@code reverse()} re-creates the subtree, which it can only do if the subtree is inside the operation — and it
 * is the reason the closure is computed on the client. A server that expanded a single-element delete into a
 * subtree would produce an operation unable to rebuild what it removed.
 */
class DeleteCascadesThroughContainmentTest {

    private static final ModelElementId LIB = ModelElementId.fromString("lib");
    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final ModelElementId CH1 = ModelElementId.fromString("ch1");
    private static final ModelElementId CH2 = ModelElementId.fromString("ch2");
    private static final ModelElementId PARA = ModelElementId.fromString("para");
    private static final ModelElementId READER = ModelElementId.fromString("reader");

    /** {@code chapters} and {@code paragraphs} own; {@code favourite} and {@code books} below do not. */
    private static final ContainmentPolicy OWNS = ContainmentPolicy.of(Set.of("chapters", "paragraphs"));

    private InMemoryProject project;
    private ProjectSpace space;

    /** {@code book -chapters-> ch1 -paragraphs-> para}, {@code book -chapters-> ch2}, plus a library and a reader. */
    @BeforeEach
    void setUp() {
        project = new InMemoryProject();
        space = new ProjectSpace("p1", project);

        ModelElement library = ModelElement.create(LIB, "Library");
        library.references("books").add(BOOK); // a plain reference, NOT containment under this policy
        project.addElement(library);

        ModelElement book = ModelElement.create(BOOK, "Book");
        book.references("chapters").add(CH1);
        book.references("chapters").add(CH2);
        project.addElement(book);

        ModelElement ch1 = ModelElement.create(CH1, "Chapter");
        ch1.references("paragraphs").add(PARA);
        project.addElement(ch1);

        project.addElement(ModelElement.create(CH2, "Chapter"));
        project.addElement(ModelElement.create(PARA, "Paragraph"));
        project.addElement(ModelElement.create(READER, "Reader"));
    }

    private ApiChangeRecorder cascading() {
        ApiChangeRecorder recorder = new ApiChangeRecorder(OWNS);
        recorder.install(space);
        return recorder;
    }

    @Test
    void deletingAParentRemovesTheWholeSubtree() {
        cascading().delete(BOOK);

        for (ModelElementId gone : List.of(BOOK, CH1, CH2, PARA)) {
            assertFalse(project.contains(gone), gone + " is inside the deleted subtree and must be gone");
        }
        assertTrue(project.contains(LIB), "the library contains nothing here — `books` is a plain reference");
        assertTrue(project.contains(READER), "an unrelated element is untouched");
    }

    /**
     * The depth matters: {@code para} is two levels down, reachable only through {@code ch1}. A closure that
     * walked one level would leave it behind, and leaving it behind is not a state anything downstream reports.
     */
    @Test
    void theCascadeIsTransitiveAndNotOneLevel() {
        cascading().delete(BOOK);
        assertFalse(project.contains(PARA), "a grandchild is as owned as a child");
    }

    @Test
    void theWholeSubtreeTravelsInOneReversibleOperation() {
        ApiChangeRecorder recorder = cascading();
        recorder.delete(BOOK);

        CreateDeleteOperation delete = soleDelete(space.pendingOperations());
        assertEquals(4, delete.elements().size(),
                "book, its two chapters and the paragraph must all ride in the one operation, or reverse() "
                        + "cannot rebuild what the delete removed");
        assertEquals(BOOK, delete.modelElementId(),
                "the head is the element the caller named; every reader that asks for `the` element of this "
                        + "operation sees elements.get(0)");

        // Reversibility is the property the single-operation shape exists for: undo restores the subtree.
        delete.reverse().apply(project);
        for (ModelElementId back : List.of(BOOK, CH1, CH2, PARA)) {
            assertTrue(project.contains(back), back + " must come back when the delete is reversed");
        }
    }

    /**
     * A cross-reference from outside into a <em>deep</em> member of the subtree. The pre-cascade scrub looked for
     * edges naming the one deleted element, so an edge naming a grandchild was invisible to it — and the cascade
     * would then remove the grandchild and strand that edge.
     */
    @Test
    void anEdgeIntoADeepMemberOfTheSubtreeIsScrubbed() {
        project.element(READER).references("favourite").add(PARA);

        cascading().delete(BOOK);

        assertTrue(project.element(READER).references("favourite").isEmpty(),
                "the reader's edge named a paragraph two levels inside the deleted subtree; leaving it would "
                        + "dangle, which is the whole reason the scrub runs before the delete");
        assertNoDanglingEdges();
    }

    /** One inbound list can name several doomed elements at once; all of them must be cleared, not just one. */
    @Test
    void anEdgeNamingSeveralDoomedElementsIsClearedEntirely() {
        project.element(READER).references("favourite").add(CH1);
        project.element(READER).references("favourite").add(PARA);
        project.element(READER).references("favourite").add(READER); // a survivor, to prove the scrub is targeted

        cascading().delete(BOOK);

        assertEquals(List.of(READER), project.element(READER).references("favourite"),
                "both doomed ids must go and the surviving one must stay");
        assertNoDanglingEdges();
    }

    /**
     * The safety property that makes this change inert for every existing caller: with nothing declared as
     * containment, the closure is the named element alone.
     */
    @Test
    void theDefaultPolicyDeletesExactlyTheNamedElement() {
        ApiChangeRecorder recorder = new ApiChangeRecorder(); // no policy — the no-arg constructor
        recorder.install(space);

        recorder.delete(BOOK);

        assertFalse(project.contains(BOOK));
        for (ModelElementId kept : List.of(CH1, CH2, PARA)) {
            assertTrue(project.contains(kept),
                    kept + " must survive: an undeclared feature is a cross-reference, and deleting through one "
                            + "would remove elements the model never said were owned");
        }
    }

    /**
     * A containment cycle is invalid state — {@code ContainmentAcyclicConstraint} reports it — but a delete that
     * hangs on invalid state is a worse failure than one that removes the reachable set and lets the constraint
     * say so. This asserts termination and the reachable set, not that the cycle is acceptable.
     */
    @Test
    void aContainmentCycleDoesNotHangTheCascade() {
        project.element(PARA).references("paragraphs").add(CH1); // para -> ch1 -> para

        cascading().delete(BOOK);

        for (ModelElementId gone : List.of(BOOK, CH1, CH2, PARA)) {
            assertFalse(project.contains(gone), gone + " is reachable from the deleted root");
        }
    }

    /**
     * A library holds its borrowed books through the {@code borrowedBooks} member of its {@code books} feature map, and
     * an EMF metamodel declares the member, not the group. Deleting the library used to leave the books behind as
     * roots, because the closure asked only about the group.
     */
    @Test
    void deletingALibraryTakesTheBooksItsFeatureMapsMemberContains() {
        ModelElementId borrowed = ModelElementId.fromString("borrowed");
        ModelElementId featured = ModelElementId.fromString("featured");
        ModelElement shelf = ModelElement.create(ModelElementId.fromString("shelf"), "Library");
        shelf.featureMap("books").add(com.humanfactor.emf.repository.model.FeatureMapEntry.ref("borrowedBooks", borrowed));
        shelf.featureMap("books").add(com.humanfactor.emf.repository.model.FeatureMapEntry.ref("featuredBooks", featured));
        project.addElement(shelf);
        project.addElement(ModelElement.create(borrowed, "Book"));
        project.addElement(ModelElement.create(featured, "Book"));
        ApiChangeRecorder recorder = new ApiChangeRecorder(ContainmentPolicy.of(Set.of("Library.borrowedBooks")));
        recorder.install(space);

        recorder.delete(shelf.id());

        assertFalse(project.contains(borrowed), "the borrowed book was contained by the deleted library");
        assertTrue(project.contains(featured), "the featured book was only referenced, through a member that does not own");
    }

    /** The state left behind is clean by every invariant the previous two stages installed. */
    @Test
    void whatRemainsSatisfiesTheContainmentInvariants() {
        project.element(READER).references("favourite").add(PARA);

        cascading().delete(BOOK);

        assertTrue(new SingleContainerConstraint(OWNS).check(project).isEmpty());
        assertTrue(new ContainmentAcyclicConstraint(OWNS).check(project).isEmpty());
        assertNoDanglingEdges();
    }

    // ---- helpers ---------------------------------------------------------------

    /** The one delete in the recorded package, whether or not it was wrapped in a scrub composite. */
    private static CreateDeleteOperation soleDelete(List<AbstractOperation> recorded) {
        for (AbstractOperation op : flatten(recorded)) {
            if (op instanceof CreateDeleteOperation cd && cd.isDelete()) {
                return cd;
            }
        }
        throw new AssertionError("no delete was recorded at all: " + recorded);
    }

    private static List<AbstractOperation> flatten(List<AbstractOperation> ops) {
        List<AbstractOperation> flat = new java.util.ArrayList<>();
        for (AbstractOperation op : ops) {
            if (op instanceof CompositeOperation composite) {
                flat.addAll(flatten(composite.subOperations()));
            } else {
                flat.add(op);
            }
        }
        return flat;
    }

    private void assertNoDanglingEdges() {
        assertNotNull(project);
        assertTrue(new ReferentialIntegrityConstraint().check(project).isEmpty(),
                "the delete left a dangling edge: " + new ReferentialIntegrityConstraint().check(project));
    }
}
