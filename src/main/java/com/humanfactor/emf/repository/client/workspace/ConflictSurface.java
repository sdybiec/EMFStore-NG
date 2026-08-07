package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.conflict.Conflict;
import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.integrity.IntegrityChecker;
import com.humanfactor.emf.repository.integrity.IntegrityViolation;
import com.humanfactor.emf.repository.integrity.ReferentialIntegrityConstraint;
import com.humanfactor.emf.repository.integrity.SiblingUniquenessConstraint;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Surfaces incoming-vs-local conflicts for a project space (spec §8.2–8.5). Pure over
 * {@code (current, local, incoming)}: it builds the unified inbox, renders a Decision semantically,
 * discloses the requires-cascade blast radius, and previews a merge on a copy — never mutating the
 * caller's project.
 */
public final class ConflictSurface {

    private final ConflictDetector detector = new ConflictDetector(new FineGrainedConflictStrategy());
    private final IntegrityChecker integrity =
            new IntegrityChecker(new SiblingUniquenessConstraint(), new ReferentialIntegrityConstraint());

    /** The unified inbox (§8.2): blocking hard Decisions + non-blocking soft warnings (op + integrity). */
    public ConflictInbox inbox(Project current, List<AbstractOperation> local, List<AbstractOperation> incoming) {
        Project merged = current.copy();
        MergeResult speculative = new Merger(detector).merge(merged, local, incoming, new PreferLocalPolicy());

        List<String> soft = new ArrayList<>();
        for (Conflict c : detector.detect(incoming, local).softConflicts()) {
            soft.add("op-conflict (soft): " + describe(c.local(), current) + " vs " + describe(c.incoming(), current));
        }
        for (IntegrityViolation v : integrity.check(merged)) {
            soft.add("integrity: " + v.message());
        }
        return new ConflictInbox(speculative.decisions(), soft);
    }

    /** Semantic rendering of a Decision (§8.3): element ids resolved to names/values. */
    public String render(Decision decision, Project project) {
        return "yours [" + join(decision.localOperations(), project)
                + "] vs incoming [" + join(decision.incomingOperations(), project) + "]";
    }

    /**
     * The requires-cascade blast radius (§8.4): the local operations that would <em>also</em> be
     * dropped if this Decision's local side is rejected (i.e. the incoming side is taken).
     */
    public Set<AbstractOperation> localBlastRadius(Decision decision, List<AbstractOperation> local) {
        Set<AbstractOperation> rejected = Collections.newSetFromMap(new IdentityHashMap<>());
        rejected.addAll(decision.localOperations());
        Set<AbstractOperation> dropped = new LinkedHashSet<>();
        for (AbstractOperation op : local) {
            // a local op is dropped if it IS rejected, or if it (transitively) requires a rejected op
            if (rejected.contains(op) || detector.requiresClosure(op, local).stream().anyMatch(rejected::contains)) {
                dropped.add(op);
            }
        }
        return dropped;
    }

    /** Speculative merge preview (§8.5): runs on a copy, so nothing in {@code current} changes. */
    public MergePreview preview(Project current, List<AbstractOperation> local,
                                List<AbstractOperation> incoming, HeadlessMergePolicy policy) {
        Project copy = current.copy();
        MergeResult result = new Merger(detector).merge(copy, local, incoming, policy);
        return new MergePreview(result.status(), result.decisions(), result.mergedPending());
    }

    // ---- rendering ----

    private String join(List<AbstractOperation> ops, Project project) {
        return ops.stream().map(o -> describe(o, project)).collect(Collectors.joining("; "));
    }

    private String describe(AbstractOperation op, Project project) {
        ModelElementId id = op.modelElementId();
        String label = id != null && project.contains(id) && project.element(id).getAttribute("name") != null
                ? project.element(id).getAttribute("name").toString()
                : (id == null ? "?" : id.value());
        if (op instanceof AttributeOperation a) {
            return label + "." + a.featureName() + "=" + a.newValue();
        }
        return op.getClass().getSimpleName() + "(" + label + ")";
    }
}
