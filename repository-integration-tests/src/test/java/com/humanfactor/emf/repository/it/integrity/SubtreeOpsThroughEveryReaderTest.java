package com.humanfactor.emf.repository.it.integrity;

import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.conflict.ConflictResult;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.validation.CommitValidator;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Does every reader of a <b>subtree</b> {@link CreateDeleteOperation} account for every element in it?
 *
 * <h2>The hazard</h2>
 * A {@code CreateDeleteOperation} carries a list of elements, and {@link CreateDeleteOperation#apply} removes or
 * adds all of them. But its id accessor answers with the head alone:
 *
 * <pre>
 *     public ModelElementId modelElementId() { return elements.get(0).id(); }
 * </pre>
 *
 * That is the right contract for a method returning one id, and it is a trap for every caller that treats the
 * answer as <em>the</em> element the operation concerns. Somebody already hit it once —
 * {@code involvedFeatures()} carries a comment saying the inherited default "would therefore account for a deep
 * delete's first element and silently ignore the rest" — and hardened that one site. The reasoning was not
 * carried to the others.
 *
 * <h2>Why this is reachable, not theoretical</h2>
 * Subtree operations are built in production, not only in tests. {@code JsonLdEditor} collects an owned subtree
 * and deletes it as one operation:
 *
 * <pre>
 *     collectOwnedSubtree(id, subtree);
 *     …
 *     recorded.add(new CreateDeleteOperation(removed, true));
 * </pre>
 *
 * and its {@code embed} does the same for creates. Both {@code WireCodec} and {@code BinaryVersionCodec} decode
 * element <em>lists</em>, so a multi-element operation also arrives over the wire from any client that sends one.
 *
 * <h2>Why a roster rather than one test per reader</h2>
 * The defect is not in any single reader; it is that a shared contract has more consumers than anyone tracked.
 * Separate tests would each pass or fail on their own and say nothing about the seventh consumer added next
 * month. The roster below is the closure as far as it is known, and it fails naming every member that is
 * head-only — so a reader added without being listed is the one thing this still cannot catch, and
 * {@link #theRosterIsNotEmpty()} at least stops the list being silently emptied.
 *
 * <p>{@code involvedFeatures} is in the roster deliberately even though it is already correct: a roster whose
 * every member fails cannot distinguish "all readers are broken" from "the probe harness is broken", and one
 * member known to pass is what separates those.
 */
class SubtreeOpsThroughEveryReaderTest {

    private static final String TYPE = "TestElement";
    private static final ModelElementId PARENT = ModelElementId.fromString("parent");
    private static final ModelElementId CHILD = ModelElementId.fromString("child");
    private static final LogMessage LOG = new LogMessage("u", Instant.EPOCH, "m");

    /** A two-element subtree: the head, and one element that only a whole-operation reader will see. */
    private static List<ModelElement> subtree() {
        return List.of(ModelElement.create(PARENT, TYPE), ModelElement.create(CHILD, TYPE));
    }

    private static CreateDeleteOperation subtreeDelete() {
        return new CreateDeleteOperation(subtree(), true);
    }

    private static CreateDeleteOperation subtreeCreate() {
        return new CreateDeleteOperation(subtree(), false);
    }

    /** An edit of the NON-head element — the operation every probe below is really about. */
    private static AbstractOperation editTheChild() {
        return new AttributeOperation(CHILD, "name", null, "edited");
    }

    private static InMemoryProject seeded() {
        InMemoryProject project = new InMemoryProject();
        for (ModelElement element : subtree()) {
            project.addElement(element);
        }
        return project;
    }

    /** One consumer of a subtree operation, and the probe that says whether it saw past the head. */
    private record Reader(String name, Runnable probe) {
    }

    private static final List<Reader> READERS = List.of(

            new Reader("CommitValidator — a subtree DELETE must remove every element from `present`", () -> {
                // The delete removes parent and child; editing the child afterwards is then an operation on an
                // element that no longer exists, and the trust boundary exists to refuse exactly that.
                try {
                    new CommitValidator().validate(seeded(),
                            new ChangePackage(List.of(subtreeDelete(), editTheChild()), LOG));
                    fail("editing `child` after a subtree delete that removed it was ACCEPTED — the validator "
                            + "dropped only the head from its `present` set, so the child looks alive");
                } catch (ValidationException expected) {
                    // Right: use after delete, refused.
                }
            }),

            new Reader("CommitValidator — a subtree CREATE must add every element to `present`", () -> {
                // The mirror image, and the more damaging direction: a legitimate commit is REJECTED.
                try {
                    new CommitValidator().validate(new InMemoryProject(),
                            new ChangePackage(List.of(subtreeCreate(), editTheChild()), LOG));
                } catch (ValidationException wrong) {
                    fail("editing `child` after a subtree create that added it was REJECTED — the validator "
                            + "registered only the head, so a valid commit is refused: " + wrong.getMessage());
                }
            }),

            new Reader("FineGrainedConflictStrategy — delete-vs-edit on a non-head element", () -> {
                Severity graded = new ConflictDetector(new FineGrainedConflictStrategy())
                        .conflicts(subtreeDelete(), editTheChild());
                if (graded != Severity.HARD) {
                    fail("deleting the subtree that contains `child` while `child` is edited graded " + graded
                            + ", not HARD — the strategy matches `refersTo(b, a.modelElementId())`, and that id "
                            + "is the head, so the edit of the child is invisible to it");
                }
            }),

            new Reader("ReservationIndex — the candidate pair must survive reservation-backed detect()", () -> {
                // Through detect(), NOT conflicts(). This entry first read
                //     ConflictDetector.reservationBacked(policy).conflicts(delete, edit)
                // and was named for Reservations.Existence — but reservationBacked GRADES with
                // FineGrainedConflictStrategy and uses reservations only to pick candidate pairs inside
                // detect(). So that probe re-ran the previous entry under a second name: it went red and green
                // with the fine-grained fix, saying nothing about reservations. A duplicate labelled as
                // coverage is worse than a gap, because it reads as a check.
                //
                // The reservation path has its own failure mode and this is it: ReservationContributors
                // .existence() reserves existence per deleted element, and a head-only reservation means the
                // index never OFFERS the delete/child-edit pair, so the (correct) grading strategy is never
                // asked. The conflict is lost before anything decides about it.
                ConflictResult result = ConflictDetector.reservationBacked(FeatureConflictPolicy.defaults())
                        .detect(List.of(subtreeDelete()), List.of(editTheChild()));
                if (!result.hasHardConflict()) {
                    fail("reservation-backed detect() found " + result.conflicts().size() + " conflict(s) "
                            + "between a subtree delete and an edit of one of its children — the index reserves "
                            + "existence for the head alone, so the pair is never nominated and the grading "
                            + "strategy never sees it");
                }
            }),

            new Reader("CreateDeleteOperation.involvedFeatures — the control, hardened already", () -> {
                int touches = subtreeDelete().involvedFeatures().size();
                if (touches != subtree().size()) {
                    fail("involvedFeatures reported " + touches + " touch(es) for a " + subtree().size()
                            + "-element subtree; this one was fixed once and has regressed, which also means "
                            + "every other verdict in this roster is now unanchored");
                }
            }));

    @Test
    void everyReaderOfASubtreeOperationAccountsForEveryElement() {
        List<String> headOnly = new ArrayList<>();
        for (Reader reader : READERS) {
            try {
                reader.probe().run();
            } catch (AssertionError | RuntimeException failure) {
                headOnly.add("  " + reader.name() + "\n      " + failure.getMessage());
            }
        }
        if (!headOnly.isEmpty()) {
            fail(headOnly.size() + " of " + READERS.size() + " readers of a subtree CreateDeleteOperation see "
                    + "only its head element:\n" + String.join("\n", headOnly));
        }
    }

    /**
     * An empty or trimmed roster would make the test above pass by iterating nothing, which is the failure this
     * repository writes every scan against. The floor is the count of readers known when this was written.
     */
    @Test
    void theRosterIsNotEmpty() {
        assertTrue(READERS.size() >= 5,
                "the roster is down to " + READERS.size() + " readers; it was written with 5, and a shorter "
                        + "roster passes by checking less rather than by anything being fixed");
        assertTrue(new LinkedHashSet<>(READERS.stream().map(Reader::name).toList()).size() == READERS.size(),
                "two readers share a name, so one of them is not being reported");
    }
}
