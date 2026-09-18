package com.humanfactor.emf.repository.validation;

import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CommitValidator} refuses a change that <b>adds</b> an edge naming an element that does not exist —
 * through any of the four structures that carry one — and goes on accepting every shape that removes, reorders
 * or forward-references within its own package.
 *
 * <h2>What this class used to assert</h2>
 * The opposite. It was written on 2026-09-18 to characterise the gap rather than close it: the boundary checked
 * the ids an operation <em>operates on</em> and never the ids it <em>points at</em>, so a create carrying a
 * reference to an absent id was accepted and surfaced afterwards as a soft conflict. That was a coherent
 * position and the note argued for keeping it. The decision went the other way the same day, and the tests were
 * flipped as part of taking it — which is exactly what the characterisation existed to force.
 *
 * <h2>The half of this that is not the new rule</h2>
 * Four of the seven tests below are there because a rule of this shape fails by being <em>too strict</em>, and it
 * fails silently in the worst way: by refusing a repair.
 *
 * <ul>
 *   <li>{@link #removingAnEdgeThatNamesAnAbsentElementIsStillAccepted()} — a merge fixes a dangling edge by
 *       removing it, and the removal names an element that is already gone. Counting removals would leave the
 *       only mechanism that repairs this condition unable to commit its repair.</li>
 *   <li>{@link #aSubtreeWhoseMembersReferenceEachOtherIsAccepted()} — one create operation carries many
 *       elements, so the targets must be checked only after all of them are registered.</li>
 *   <li>{@link #aReferenceToAnElementCreatedEarlierInThePackageIsAccepted()} — the ordinary create-then-link
 *       shape every recorder produces.</li>
 *   <li>{@link #deletingAnElementSomethingElseStillPointsAtIsStillAccepted()} — the stated limit, pinned so it
 *       is a decision and not an oversight.</li>
 * </ul>
 */
class DanglingReferenceTargetsAreRefusedTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId note = ModelElementId.fromString("note");
    private final ModelElementId chapter = ModelElementId.fromString("chapter");
    /** Never created, never in the base state, never mentioned by anything that exists. */
    private final ModelElementId phantom = ModelElementId.fromString("phantom");

    private final LogMessage log = new LogMessage("u", Instant.EPOCH, "m");

    private InMemoryProject base() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage cp(AbstractOperation... ops) {
        return new ChangePackage(List.of(ops), log);
    }

    private ModelElement noteCiting(ModelElementId target) {
        ModelElement element = ModelElement.create(note, "Note");
        element.references("cites").add(target);
        return element;
    }

    private ValidationException refused(ChangePackage cp) {
        return assertThrows(ValidationException.class, () -> new CommitValidator().validate(base(), cp));
    }

    @Test
    void aCreateCarryingAReferenceToAnAbsentElementIsRefused() {
        ValidationException refused = refused(cp(new CreateDeleteOperation(noteCiting(phantom), false)));
        assertTrue(refused.getMessage().contains("reference to unknown element"), refused.getMessage());
        assertTrue(refused.getMessage().contains("phantom"),
                "the message must name the target that is missing: " + refused.getMessage());
        assertTrue(refused.getMessage().contains("cites"),
                "and the feature that would have held it: " + refused.getMessage());
    }

    @Test
    void anAddOfAReferenceToAnAbsentTargetIsRefused() {
        ValidationException refused =
                refused(cp(new MultiReferenceOperation(book, "cites", true, 0, List.of(phantom))));
        assertTrue(refused.getMessage().contains("reference to unknown element"), refused.getMessage());
        assertTrue(refused.getMessage().contains("phantom"), refused.getMessage());
    }

    /**
     * All four edge-bearing structures, each on its own operation, each refused. The map key is the one worth
     * having a case for: a key does not look like a reference until you remember the model permits
     * element-valued keys.
     */
    @Test
    void theRuleReachesAllFourEdgeStructures() {
        assertTrue(refused(cp(new MultiReferenceOperation(book, "cites", true, 0, List.of(phantom))))
                .getMessage().contains("(reference)"), "plain reference");
        assertTrue(refused(cp(new FeatureMapOperation(book, "mixed", true, 0,
                FeatureMapEntry.ref("cites", phantom))))
                .getMessage().contains("(feature-map entry)"), "feature-map entry");
        assertTrue(refused(cp(new MapOperation(book, "byName", "k", null, MapValue.ref(phantom))))
                .getMessage().contains("(map value)"), "map value");
        assertTrue(refused(cp(new MapOperation(book, "byElement", phantom, null, MapValue.datatype("x"))))
                .getMessage().contains("(map key)"), "map key");
    }

    /**
     * The repair must stay commitable. {@code Merger.scrubDanglingReferences} emits precisely this: a removal
     * whose value names an element that is no longer there.
     */
    @Test
    void removingAnEdgeThatNamesAnAbsentElementIsStillAccepted() {
        assertDoesNotThrow(() -> new CommitValidator().validate(base(),
                cp(new MultiReferenceOperation(book, "cites", false, 0, List.of(phantom)))),
                "a scrub names the element it is removing, and that element is gone by construction");
        assertDoesNotThrow(() -> new CommitValidator().validate(base(),
                cp(new FeatureMapOperation(book, "mixed", false, 0, FeatureMapEntry.ref("cites", phantom)))),
                "the feature-map half of the same scrub");
        assertDoesNotThrow(() -> new CommitValidator().validate(base(),
                cp(new MapOperation(book, "byName", "k", MapValue.ref(phantom), null))),
                "and the map half, where a removal is a null new value");
    }

    /** One create operation carries a whole subtree; its members may name each other. */
    @Test
    void aSubtreeWhoseMembersReferenceEachOtherIsAccepted() {
        ModelElement parent = ModelElement.create(note, "Note");
        parent.references("chapters").add(chapter);
        ModelElement child = ModelElement.create(chapter, "Chapter");
        child.references("partOf").add(note);

        assertDoesNotThrow(() -> new CommitValidator().validate(base(),
                cp(new CreateDeleteOperation(List.of(parent, child), false))),
                "targets are checked only once every element of the operation is registered");
    }

    @Test
    void aReferenceToAnElementCreatedEarlierInThePackageIsAccepted() {
        assertDoesNotThrow(() -> new CommitValidator().validate(base(),
                cp(new CreateDeleteOperation(ModelElement.create(note, "Note"), false),
                        new MultiReferenceOperation(book, "cites", true, 0, List.of(note)))));
    }

    /**
     * The shape that made the first version of this rule wrong, pinned so it cannot be re-tightened by accident.
     *
     * <p>Written as a forward walk, the target rule refused the ExtendedLibrary sample tour's own share: the EMF
     * notification recorder emits the containment add before the create for the element being added. That is
     * well-formed — {@code MultiReferenceOperation.apply} puts an id into a list and asks nothing about it — and
     * nothing in this system has ever required creates to come first. A forward walk over targets would not have
     * been a stricter boundary, it would have been a new ordering contract invented at the boundary and imposed
     * on every recorder at once.
     */
    @Test
    void aReferenceToAnElementCreatedLaterInThePackageIsAccepted() {
        assertDoesNotThrow(() -> new CommitValidator().validate(base(),
                cp(new MultiReferenceOperation(book, "cites", true, 0, List.of(note)),
                        new CreateDeleteOperation(ModelElement.create(note, "Note"), false))),
                "link-before-create is what the EMF recorder emits for a containment add");
    }

    /**
     * A merge does not repair a dangling edge by dropping the operation that made it — it keeps the operation and
     * appends a compensating removal, and {@code Merger}'s phase 2b says so in as many words. So this package,
     * which names an element that no longer exists and then takes the edge away again, is what every rebase past
     * a concurrent delete produces.
     *
     * <p>The rule read each operation alone until the contention torture harness refused a real one of these:
     * {@code reference to unknown element: b19.editor -> victim-0}. The contract is about the package's net
     * effect, and a rule that reads operations alone contradicts an invariant the merge already maintains.
     */
    @Test
    void anAddCompensatedByARemovalInTheSamePackageIsAccepted() {
        assertDoesNotThrow(() -> new CommitValidator().validate(base(),
                cp(new MultiReferenceOperation(book, "cites", true, 0, List.of(phantom)),
                        new MultiReferenceOperation(book, "cites", false, 0, List.of(phantom)))),
                "the merge's compensate-don't-drop repair must stay commitable");
    }

    /** The compensation has to be for the same edge; a removal elsewhere does not license the add. */
    @Test
    void aRemovalOfADifferentEdgeDoesNotLicenseTheAdd() {
        ValidationException refused = refused(
                cp(new MultiReferenceOperation(book, "cites", true, 0, List.of(phantom)),
                        new MultiReferenceOperation(book, "editor", false, 0, List.of(phantom))));
        assertTrue(refused.getMessage().contains("cites"),
                "the add on cites is still unbalanced: " + refused.getMessage());
    }

    /**
     * The limit, pinned. This is a forward walk over the operations, so it refuses a package that
     * <b>introduces</b> a dangling edge and not one that <b>creates</b> one by deleting. Catching that needs a
     * check over the resulting state, and that cost has not been taken.
     */
    @Test
    void deletingAnElementSomethingElseStillPointsAtIsStillAccepted() {
        InMemoryProject state = base();
        ModelElement cited = ModelElement.create(note, "Note");
        state.addElement(cited);
        state.element(book).references("cites").add(note);

        assertDoesNotThrow(() -> new CommitValidator().validate(state,
                cp(new CreateDeleteOperation(cited, true))),
                "book.cites still names note afterwards; the state check is what reports that, not this");
    }

    /** The rule is about targets, and the subject rule it sits beside is unchanged. */
    @Test
    void theSubjectRuleStillRefusesTheSameIdAsAnOperationSubject() {
        ValidationException refused = refused(cp(new AttributeOperation(phantom, "text", null, "hi")));
        assertTrue(refused.getMessage().contains("use before create"), refused.getMessage());
        assertTrue(refused.getMessage().contains("phantom"), refused.getMessage());
    }
}
