package com.humanfactor.emf.repository.validation;

import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.integrity.IntegrityViolation;
import com.humanfactor.emf.repository.integrity.ReferentialIntegrityConstraint;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What {@link CommitValidator} checks is the ids an operation <b>operates on</b>, never the ids it
 * <b>points at</b> — so a package whose reference target does not exist is accepted, and the dangling edge
 * surfaces afterwards as a soft conflict.
 *
 * <h2>Why this is a characterisation and not a failing test</h2>
 * This is today's behaviour and the tests below assert it, rather than asserting the behaviour someone might
 * prefer. Tightening the boundary to reject a dangling target would change what a trust boundary <em>asserts</em>,
 * which is a decision to raise and not a fix to apply — and it is not obviously the right one:
 * {@code ReferentialIntegrityConstraint} exists precisely because a dangling reference is treated here as an
 * advisory condition of a state, in the same family as a containment cycle, rather than as a malformed request.
 * See <a href="../../../../../../../../docs/design/dangling-references.md">the design note</a>, which names the
 * three behaviours EMF offers and the one boundary in this system where all three would be coherent.
 *
 * <p>So the value of these tests is that the gap stops being a reading of the source. It was written down as an
 * unproven claim in that note, load-bearing for the option the note recommends; this is the proof, and it is
 * pinned, so a later decision to close the gap fails here and has to be taken deliberately rather than arriving
 * as a side effect.
 *
 * <h2>The third test is the one that makes the other two mean anything</h2>
 * "Accepted" is only interesting if the validator was awake. {@link #theSameAbsentIdIsRefusedTheMomentItIsTheSubject()}
 * uses the <em>same</em> missing id as the subject of an operation instead of the target of one and watches it be
 * refused, so a green result here reports a boundary that discriminates rather than a boundary that is off.
 */
class DanglingReferenceTargetsCrossTheTrustBoundaryTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId note = ModelElementId.fromString("note");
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

    /** An element carrying an edge to {@code phantom}, as a create would deliver it over the wire. */
    private ModelElement noteCiting(ModelElementId target) {
        ModelElement element = ModelElement.create(note, "Note");
        element.references("cites").add(target);
        return element;
    }

    @Test
    void aCreateCarryingAReferenceToAnAbsentElementIsAccepted() {
        assertDoesNotThrow(() -> new CommitValidator().validate(base(),
                cp(new CreateDeleteOperation(noteCiting(phantom), false))),
                "the create registers the element's id and never looks at what the element points at");
    }

    @Test
    void anAddOfAReferenceToAnAbsentTargetIsAccepted() {
        assertDoesNotThrow(() -> new CommitValidator().validate(base(),
                cp(new MultiReferenceOperation(book, "cites", true, 0, List.of(phantom)))),
                "a feature operation is checked for its owner, and the owner is book, which exists");
    }

    /**
     * The contrast that makes the two above a finding rather than a null result: the boundary is on, it is
     * checking this very id, and what decides the outcome is whether the id is the subject or the target.
     */
    @Test
    void theSameAbsentIdIsRefusedTheMomentItIsTheSubject() {
        ValidationException refused = assertThrows(ValidationException.class,
                () -> new CommitValidator().validate(base(),
                        cp(new AttributeOperation(phantom, "text", null, "hi"))));
        assertTrue(refused.getMessage().contains("use before create"), refused.getMessage());
        assertTrue(refused.getMessage().contains("phantom"),
                "the message must name the id the boundary refused: " + refused.getMessage());
    }

    /**
     * What the boundary admits, the state check reports — which is the behaviour the design note calls
     * {@code RECORD}: accepted, then advisory.
     */
    @Test
    void whatTheBoundaryAdmitsIsReportedAfterTheFactAsASoftConflict() {
        InMemoryProject state = base();
        ChangePackage accepted = cp(new CreateDeleteOperation(noteCiting(phantom), false));
        new CommitValidator().validate(state, accepted);
        for (AbstractOperation op : accepted.operations()) {
            op.apply(state);
        }

        List<IntegrityViolation> violations = new ReferentialIntegrityConstraint().check(state);

        assertEquals(1, violations.size(), "expected exactly the dangling edge, found " + violations);
        IntegrityViolation dangling = violations.get(0);
        assertEquals("referential-integrity", dangling.constraint());
        assertTrue(dangling.message().contains("phantom"),
                "the violation must name the absent target: " + dangling.message());
        assertTrue(dangling.message().contains("cites"),
                "the violation must name the feature holding the edge: " + dangling.message());
        assertTrue(dangling.elements().contains(note) && dangling.elements().contains(phantom),
                "the violation must name both ends: " + dangling.elements());
    }
}
