package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.clientkit.sync.ElementAwareOperationRenderer;
import com.humanfactor.emf.repository.clientkit.sync.NameResolver;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds the {@link DecisionRenderer} for the Merge Wizard so its "yours vs incoming" rows read like the rest of the
 * sync surfaces (drill-down {@code vellum-rcp-commit-update-dialogs.md} §2): element ids resolved to names through the
 * shared {@link ElementAwareOperationRenderer}, layered under the choose-side {@link FileConflictRenderer} for file
 * attachments. Names resolve against the same project the {@code ConflictInbox} was computed over, overlaying the
 * elements captured in the conflict's own create/delete operations so a created/deleted element still resolves.
 */
public final class MergeDescriptions {

    private MergeDescriptions() {
    }

    /** An element-aware, file-aware renderer for the conflicts in {@code inbox} against {@code project}. */
    public static DecisionRenderer forInbox(Project project, ConflictInbox inbox) {
        NameResolver names = NameResolver.withCapturedElements(NameResolver.forProject(project), operationsOf(inbox));
        return new FileConflictRenderer(project, DecisionRenderer.basic(new ElementAwareOperationRenderer(names)));
    }

    /** Every operation on either side of every decision — the elements whose captured names the overlay needs. */
    private static List<AbstractOperation> operationsOf(ConflictInbox inbox) {
        List<AbstractOperation> operations = new ArrayList<>();
        for (Decision decision : inbox.decisions()) {
            operations.addAll(decision.localOperations());
            operations.addAll(decision.incomingOperations());
        }
        return operations;
    }
}
