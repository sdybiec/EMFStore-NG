package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.clientkit.sync.OperationRenderer;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Renders one merge {@link Decision} as a "yours vs incoming" label for a Merge Wizard row (drill-down
 * {@code vellum-rcp-merge-wizard.md}). The basic renderer summarizes each side through the shared
 * {@link OperationRenderer}; the UI can supply a richer, element-aware renderer (the eventual
 * {@code ConflictSurface.render} binding, which resolves ids to names against the project).
 */
@FunctionalInterface
public interface DecisionRenderer {

    String render(Decision decision);

    static DecisionRenderer basic() {
        return basic(OperationRenderer.basic());
    }

    static DecisionRenderer basic(OperationRenderer operations) {
        return decision -> "yours [" + labels(decision.localOperations(), operations)
                + "] vs incoming [" + labels(decision.incomingOperations(), operations) + "]";
    }

    private static String labels(List<AbstractOperation> ops, OperationRenderer renderer) {
        return ops.stream().map(renderer::label).collect(Collectors.joining(", "));
    }
}
