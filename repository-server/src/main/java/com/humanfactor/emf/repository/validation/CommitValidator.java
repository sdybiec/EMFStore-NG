package com.humanfactor.emf.repository.validation;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import com.humanfactor.emf.repository.api.ValidationException;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Trust-boundary validation of a client change package before it is appended (spec §14.1).
 * The server never trusts client operations blindly; a package that fails is rejected
 * without any state change.
 *
 * <p>Checks performed against the base state:
 * <ul>
 *   <li><b>Bounded</b> — primitive-operation count within the configured maximum (§14.7).</li>
 *   <li><b>Referential / create-before-use</b> — every operated element exists in the base
 *       state or is created by an earlier operation in the package; a delete targets an
 *       existing element; a create targets an element that does <em>not</em> yet exist.</li>
 * </ul>
 *
 * <p>The three existence rules are one rule stated three times, and the create half was missing until
 * 2026-09-16 — the branch was an unconditional registration, so a create of an element already in the base
 * state passed. What that admitted is a package the server cannot represent: two creates for one id, each
 * carrying its own containment, both surviving into the accepted history. It is the kind of gap a reader
 * skips over because the neighbouring rule reads as complete.</p>
 * (Metamodel-type validity is checked by the EMF-bound validator in production.)
 */
public final class CommitValidator {

    private final int maxOperations;

    public CommitValidator() {
        this(100_000);
    }

    public CommitValidator(int maxOperations) {
        this.maxOperations = maxOperations;
    }

    public void validate(Project baseState, ChangePackage changePackage) {
        Set<ModelElementId> present = new HashSet<>();
        for (ModelElementId id : baseState.elementIds()) {
            present.add(id);
        }
        int[] count = {0};
        walk(changePackage.operations(), present, count);
        if (count[0] > maxOperations) {
            throw new ValidationException("change package too large: "
                    + count[0] + " operations (max " + maxOperations + ")");
        }
    }

    private void walk(List<AbstractOperation> ops, Set<ModelElementId> present, int[] count) {
        for (AbstractOperation op : ops) {
            if (op instanceof CompositeOperation c) {
                walk(c.subOperations(), present, count);
                continue;
            }
            count[0]++;
            if (op instanceof CreateDeleteOperation cd) {
                // EVERY element, not cd.modelElementId(). That accessor answers with elements.get(0) — the right
                // contract for a method returning one id, and wrong here, because `apply` adds or removes the
                // whole list. Reading the head alone made this trust boundary wrong in both directions: a
                // subtree delete left its children in `present`, so a later operation on one of them was
                // ACCEPTED after the element was gone; and a subtree create registered only the head, so a
                // legitimate edit of a freshly created child was REJECTED as use-before-create.
                //
                // Not hypothetical: JsonLdEditor builds both shapes from collectOwnedSubtree, and WireCodec and
                // BinaryVersionCodec both decode element lists, so one also arrives from any client that sends
                // one. Guarded by SubtreeOpsThroughEveryReaderTest, which found this and three siblings.
                for (ModelElement element : cd.elements()) {
                    ModelElementId id = element.id();
                    if (cd.isDelete()) {
                        if (!present.contains(id)) {
                            throw new ValidationException("delete of unknown element: " + id);
                        }
                        present.remove(id);
                    } else if (!present.add(id)) {
                        // The mirror of the rule above, and it was missing: this branch was an unconditional
                        // add, so a create naming an element the base state already holds was ACCEPTED. The
                        // asymmetry is easy to miss precisely because the delete side reads as thorough.
                        //
                        // What it costs is not an error the client sees; it is a second element that is
                        // supposed to be one. The accepted history then contains two creates for one id, and
                        // whatever containment each carried both survive — a power-cut soak reached exactly
                        // this and the head came out holding one element in two containers, which reads as a
                        // merge defect and is not one. Rejecting here turns an unrepresentable state into a
                        // refused commit, which is what a trust boundary is for.
                        //
                        // Set.add answers the question and performs the registration in one step, so the
                        // check cannot drift out of step with what it guards.
                        throw new ValidationException("create of existing element: " + id);
                    }
                }
            } else if (op instanceof FeatureOperation fo) {
                requirePresent(present, fo.modelElementId());
                if (op instanceof ReparentOperation r) {
                    // modelElementId() is the CHILD for this operation — its pairing key, not the element it
                    // writes. The elements it writes are the two parents, and reading the key alone let a
                    // reparent naming a parent that does not exist through the boundary. Fourth independent copy
                    // of "what ids does this operation name" to need teaching about it, after
                    // FineGrainedConflictStrategy.referencedIds, ReservationContributors.uses and
                    // involvedModelElements().
                    //
                    // The old parent as well as the new one: a reparent out of an element that is not there is
                    // as much a use-before-create as one into it, and ReparentOperation.apply reads both.
                    requirePresent(present, r.oldParent());
                    requirePresent(present, r.newParent());
                }
            }
        }
    }

    /** One message for the one rule; the id it names says which element was missing. */
    private static void requirePresent(Set<ModelElementId> present, ModelElementId id) {
        if (!present.contains(id)) {
            throw new ValidationException("operation on unknown element (use before create): " + id);
        }
    }
}
