package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.io.Serializable;
import java.util.List;

/**
 * Root of the operation taxonomy (spec §4.2). An operation is a reversible
 * transformation of a {@link Project}.
 *
 * <p>Contracts (spec §4.2, §8):
 * <ul>
 *   <li><b>Application robustness</b> — {@link #apply(Project)} never throws; when it
 *       refers to elements or values that do not exist it is a no-op (zero effect).</li>
 *   <li><b>Reverse determinism</b> — {@code reverse().reverse()} equals the original.</li>
 *   <li><b>Cancellation</b> — applying {@code o} then {@code o.reverse()} restores the
 *       prior project state.</li>
 * </ul>
 */
public abstract class AbstractOperation implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Transforms the project as described by this operation (robust; may be a no-op). */
    public abstract void apply(Project project);

    /** The inverse operation. {@code reverse().reverse()} must equal this operation. */
    public abstract AbstractOperation reverse();

    /**
     * Returns a normalized, semantically-equivalent operation (spec §5.3). The default
     * is identity; composites override to flatten and drop inert sub-operations.
     */
    public AbstractOperation canonize() {
        return this;
    }

    /** The primary element this operation refers to (may be {@code null} for a composite). */
    public abstract ModelElementId modelElementId();

    /** Direct sub-operations (composites); primitives return an empty list. */
    public List<AbstractOperation> subOperations() {
        return List.of();
    }
}
