package com.humanfactor.emf.repository.validation;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureOperation;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import com.humanfactor.emf.repository.api.ValidationException;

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
                ModelElementId id = cd.modelElementId();
                if (cd.isDelete()) {
                    if (!present.contains(id)) {
                        throw new ValidationException("delete of unknown element: " + id);
                    }
                    present.remove(id);
                } else {
                    present.add(id);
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
