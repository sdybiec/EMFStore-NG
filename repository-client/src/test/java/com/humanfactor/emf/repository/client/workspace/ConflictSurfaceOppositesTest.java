package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bidirectional opposite-endpoint overlay on a conflict surface: the conflict <b>neither operation names</b>.
 *
 * <h2>The shape, in the shipped sample metamodel's own terms</h2>
 * ExtLibrary declares {@code Writer.books} opposite {@code Book.author}, and {@code author} is single-valued. So
 * {@code grimm.books += tale} implies {@code tale.author = grimm}, and {@code andersen.books += tale} implies
 * {@code tale.author = andersen}. Two actors doing one each have written to <em>different owners</em> —
 * {@code grimm} and {@code andersen} — so the pairwise detector never pairs them and the merge grades nothing.
 * The book ends up in both writers' lists with one author slot, and which writer wins is whoever committed last.
 *
 * <p>This is the same family as the containment invariants next door: a contradiction visible only at an endpoint
 * neither operation mentions. It differs in being a <b>hard</b> conflict rather than a soft warning, because
 * unlike a containment cycle there is no coherent state to report afterwards — the single slot holds one value
 * and the other actor's edit is simply gone.
 *
 * <h2>Why it is opt-in, and why that is not a flag</h2>
 * The overlay needs to know which feature names are 1:1, and that is a fact about a metamodel. With an empty set
 * it is inert — so a default would install a control on every surface that grades nothing, the shape this
 * repository's readiness audit names and the reason the containment constraints are opt-in too.
 */
class ConflictSurfaceOppositesTest {

    private static final ModelElementId GRIMM = ModelElementId.fromString("grimm");
    private static final ModelElementId ANDERSEN = ModelElementId.fromString("andersen");
    private static final ModelElementId TALE = ModelElementId.fromString("tale");

    /** As ExtLibrary declares it: {@code Book.author} is the single-valued end of {@code Writer.books}. */
    private static final Set<String> AUTHOR_IS_SINGLE_VALUED = Set.of("author");

    private static Project library() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(new InMemoryModelElement(GRIMM, "Writer"));
        p.addElement(new InMemoryModelElement(ANDERSEN, "Writer"));
        p.addElement(new InMemoryModelElement(TALE, "Book"));
        return p;
    }

    /**
     * {@code writer.books += tale}, <b>carrying the opposite the metamodel declares</b>.
     *
     * <p>The {@code oppositeFeature} argument is load-bearing and easy to leave null — this test did, and the
     * overlay silently graded nothing, because {@code OppositeReservations} needs a name to look up in the
     * single-valued set. In production {@code NotificationTranslator} fills it from
     * {@code EmfModelMapper.oppositeFeatureName}, so a recorded operation always carries it; an operation built
     * by hand without it is invisible to this dimension, which is worth knowing when reading a run that
     * reported nothing.
     */
    private static AbstractOperation claims(ModelElementId writer) {
        return new MultiReferenceOperation(writer, "books", true, "author", true, 0, List.of(TALE));
    }

    @Test
    void twoWritersClaimingOneBookAreUngradedWithoutTheOverlay() {
        Project current = library();
        AbstractOperation local = claims(GRIMM);
        AbstractOperation incoming = claims(ANDERSEN);
        local.apply(current);

        ConflictInbox box = new ConflictSurface().inbox(current, List.of(local), List.of(incoming));

        assertTrue(box.decisions().isEmpty(),
                "ungraded is the premise this overlay exists to change, not an accident: " + box.decisions());
    }

    @Test
    void theOverlayGradesThemAsAContradictionNeitherOperationNames() {
        Project current = library();
        AbstractOperation local = claims(GRIMM);
        AbstractOperation incoming = claims(ANDERSEN);
        local.apply(current);

        ConflictInbox box = new ConflictSurface().withOpposites(AUTHOR_IS_SINGLE_VALUED)
                .inbox(current, List.of(local), List.of(incoming));

        assertFalse(box.decisions().isEmpty(),
                "the single-valued opposite endpoint tale.author is forced to two owners");
    }

    /** The overlay raises severity; it must not invent a conflict where the endpoint is not contested. */
    @Test
    void twoWritersClaimingDifferentBooksStayUngraded() {
        ModelElementId other = ModelElementId.fromString("other");
        InMemoryProject current = (InMemoryProject) library();
        current.addElement(new InMemoryModelElement(other, "Book"));
        AbstractOperation local = claims(GRIMM);
        AbstractOperation incoming =
                new MultiReferenceOperation(ANDERSEN, "books", true, "author", true, 0, List.of(other));
        local.apply(current);

        ConflictInbox box = new ConflictSurface().withOpposites(AUTHOR_IS_SINGLE_VALUED)
                .inbox(current, List.of(local), List.of(incoming));

        assertTrue(box.decisions().isEmpty(),
                "different books, different endpoints, nothing contested: " + box.decisions());
    }

    /**
     * A feature name that is <em>not</em> declared single-valued gets no overlay, which is what makes the set the
     * control rather than the {@code bidirectional} flag on the operation.
     */
    @Test
    void anOppositeThatIsNotSingleValuedIsNotGraded() {
        Project current = library();
        AbstractOperation local = claims(GRIMM);
        AbstractOperation incoming = claims(ANDERSEN);
        local.apply(current);

        ConflictInbox box = new ConflictSurface().withOpposites(Set.of("somethingElse"))
                .inbox(current, List.of(local), List.of(incoming));

        assertTrue(box.decisions().isEmpty(), "author is not in the set, so nothing is 1:1: " + box.decisions());
    }

    /**
     * The composition a copy seam gets wrong: each {@code with…} must carry the other's configuration, so the
     * order they are applied in cannot matter. Asserted in both orders because one of them passing is exactly
     * what a one-sided copy looks like.
     */
    @Test
    void containmentAndOppositesCompose() {
        ContainmentPolicy owns = ContainmentPolicy.of(Set.of("owns"));

        ConflictSurface both = new ConflictSurface().withContainment(owns).withOpposites(AUTHOR_IS_SINGLE_VALUED);
        ConflictSurface reversed = new ConflictSurface().withOpposites(AUTHOR_IS_SINGLE_VALUED).withContainment(owns);

        assertEquals(AUTHOR_IS_SINGLE_VALUED, both.opposites());
        assertTrue(both.containment().isPresent(), "withOpposites dropped the containment policy");
        assertEquals(AUTHOR_IS_SINGLE_VALUED, reversed.opposites(), "withContainment dropped the opposites");
        assertTrue(reversed.containment().isPresent());
    }

    /** The no-arg surface is unchanged — the assertion that keeps "opt-in" true. */
    @Test
    void theNoArgSurfaceInstallsNoOverlay() {
        assertEquals(Set.of(), new ConflictSurface().opposites());
    }
}
