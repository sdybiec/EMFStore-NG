package com.humanfactor.emf.repository.history;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.ReferenceOperation;

import java.util.List;

/** Summarizes a list of operations into a {@link ChangeSummary} (spec §6.3, §11). */
public final class OperationStats {

    private OperationStats() {
    }

    public static ChangeSummary summarize(List<AbstractOperation> operations) {
        int[] c = new int[6]; // primitives, creates, deletes, attr, ref, composites
        count(operations, c);
        return new ChangeSummary(c[0], c[1], c[2], c[3], c[4], c[5]);
    }

    private static void count(List<AbstractOperation> ops, int[] c) {
        for (AbstractOperation op : ops) {
            if (op instanceof CompositeOperation composite) {
                c[5]++; // composite node
                count(composite.subOperations(), c);
            } else if (op instanceof CreateDeleteOperation cd) {
                c[0]++;
                if (cd.isDelete()) {
                    c[2]++;
                } else {
                    c[1]++;
                }
            } else if (op instanceof AttributeOperation) {
                c[0]++;
                c[3]++;
            } else if (op instanceof ReferenceOperation) {
                c[0]++;
                c[4]++;
            } else {
                c[0]++;
            }
        }
    }
}
