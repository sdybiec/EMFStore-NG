package com.humanfactor.emf.repository.validation;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureOperation;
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
 *       existing element.</li>
 * </ul>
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
                    } else {
                        present.add(id);
                    }
                }
            } else if (op instanceof FeatureOperation fo) {
                if (!present.contains(fo.modelElementId())) {
                    throw new ValidationException(
                            "operation on unknown element (use before create): " + fo.modelElementId());
                }
            }
        }
    }
}
