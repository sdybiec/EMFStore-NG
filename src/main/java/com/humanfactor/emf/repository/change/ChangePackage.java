package com.humanfactor.emf.repository.change;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.Canonization;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * The ordered list of operations that transform one version into the next, plus its
 * {@link LogMessage} (spec §4.3). This is the fine-grained, attribute-level change log
 * unit stored per version.
 */
public final class ChangePackage implements Serializable {

    private static final long serialVersionUID = 1L;

    private final List<AbstractOperation> operations;
    private final LogMessage logMessage;

    public ChangePackage(List<AbstractOperation> operations, LogMessage logMessage) {
        this.operations = List.copyOf(operations);
        this.logMessage = logMessage;
    }

    public List<AbstractOperation> operations() {
        return operations;
    }

    public LogMessage logMessage() {
        return logMessage;
    }

    public int size() {
        return operations.size();
    }

    /** Applies every operation in order to the project. */
    public void apply(Project project) {
        for (AbstractOperation op : operations) {
            op.apply(project);
        }
    }

    /** A change package that undoes this one (reversed operations, each reversed). */
    public ChangePackage reverse() {
        List<AbstractOperation> reversed = new ArrayList<>(operations.size());
        for (int i = operations.size() - 1; i >= 0; i--) {
            reversed.add(operations.get(i).reverse());
        }
        return new ChangePackage(reversed, logMessage);
    }

    /**
     * Canonizes the operation list (spec §5.3): each operation is normalized, then the sequence is reduced —
     * inverse-adjacent pairs annihilate, sequential attribute sets merge, inert operations drop.
     */
    public ChangePackage canonize() {
        return new ChangePackage(Canonization.canonize(operations), logMessage);
    }
}
