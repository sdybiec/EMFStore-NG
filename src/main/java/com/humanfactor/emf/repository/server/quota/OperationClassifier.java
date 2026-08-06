package com.humanfactor.emf.repository.server.quota;

import com.humanfactor.emf.repository.operation.AbstractOperation;

/**
 * Maps a leaf operation to the <em>type key</em> the per-operation-type {@link CommitQuota} charges
 * it against (spec §4.2, §13.2). Composites are flattened to their leaves before classification, so
 * a classifier only ever sees primitive operations. Pluggable: the default {@link #byLeafType()}
 * keys by the operation's class name (e.g. {@code AttributeOperation}); a coarser classifier can
 * fold related kinds into one bucket (e.g. all reference operations → {@code "reference"}).
 */
@FunctionalInterface
public interface OperationClassifier {

    /** The type key for a single leaf operation; never {@code null}. */
    String classify(AbstractOperation leafOperation);

    /** The default: keys by the operation's simple class name. */
    static OperationClassifier byLeafType() {
        return op -> op.getClass().getSimpleName();
    }
}
