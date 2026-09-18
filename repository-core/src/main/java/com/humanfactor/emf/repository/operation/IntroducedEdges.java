package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The edges a change would make the model hold: every {@code (feature, target)} an operation <b>adds</b>, and
 * every one an element carries.
 *
 * <h2>Why a fourth reader, stated plainly</h2>
 * Three readers already answer a question of this family, and each answers a <em>different</em> one:
 *
 * <ul>
 *   <li>{@code AbstractOperation.involvedModelElements()} — subject <em>and</em> ends, for scoping history to an
 *       element;</li>
 *   <li>{@code FineGrainedConflictStrategy.referencedIds} — both ends of a link including the <em>old</em> value,
 *       because a conflict detector must see an edge being torn down as well as one being built;</li>
 *   <li>{@code ReservationContributors.uses} — what a change reserves.</li>
 * </ul>
 *
 * <p>This one answers "what would this point at that it does not point at now", which is the question a trust
 * boundary asks and none of the three above answers. The difference is not cosmetic: a merge repairs a dangling
 * edge by <b>removing</b> it, and {@code Merger.scrubDanglingReferences} emits exactly that — a removal naming an
 * element that is already gone. A reader that counted removals would refuse the repair.
 *
 * <p>So: <b>adds only.</b> Removals and reorders introduce no edge and are not reported here, which is what keeps
 * every existing repair path commitable.
 *
 * <h2>Four structures, not one</h2>
 * References, feature-map entries, map <em>values</em>, and map <em>keys</em> — a map keyed by
 * {@link ModelElementId}, where the key itself is the edge. Three of the four once dangled silently because four
 * separate walkers each promised "every edge" and each walked {@code allReferences()} alone; they were also each
 * other's only backstop, so one shared blind spot hid all of them. {@code EveryEdgeBearingFeatureIsKnownTest} is
 * the canary that fails when the model grows a fifth, and it names this class among the code to update.
 */
public final class IntroducedEdges {

    private IntroducedEdges() {
    }

    /** One outbound edge: the feature holding it, the element it names, and which structure carries it. */
    public record Edge(String feature, ModelElementId target, String via) {
    }

    /**
     * The edges {@code op} would add. Removals, reorders and old values are deliberately absent — see the class
     * note; a create contributes nothing here, because the elements it brings are enumerated by
     * {@link #of(ModelElement)} once their own ids are known to exist.
     */
    public static List<Edge> of(AbstractOperation op) {
        List<Edge> edges = new ArrayList<>();
        if (op instanceof MReferenceMoveOperation || op instanceof FeatureMapMoveOperation) {
            return edges; // a reorder of entries that are already there
        }
        if (op instanceof MultiReferenceOperation m) {
            if (m.isAdd()) {
                for (ModelElementId value : m.values()) {
                    edges.add(new Edge(m.featureName(), value, "reference"));
                }
            }
        } else if (op instanceof SingleReferenceOperation sr) {
            if (sr.newValue() != null) {
                edges.add(new Edge(sr.featureName(), sr.newValue(), "reference"));
            }
        } else if (op instanceof MapOperation mp) {
            if (mp.newValue() != null) {
                // The entry is being set. Both halves can be an edge, and the key is the one that does not look
                // like one until you remember this model permits element-valued keys.
                if (mp.key() instanceof ModelElementId keyTarget) {
                    edges.add(new Edge(mp.featureName(), keyTarget, "map key"));
                }
                if (mp.newValue().isReference()) {
                    edges.add(new Edge(mp.featureName(), mp.newValue().reference(), "map value"));
                }
            }
        } else if (op instanceof FeatureMapOperation fm) {
            if (fm.isAdd() && fm.entry() != null && fm.entry().isReference()) {
                edges.add(new Edge(fm.featureName(), fm.entry().value().reference(), "feature-map entry"));
            }
        }
        return edges;
    }

    /**
     * The mirror: the edges {@code op} would <b>remove</b>.
     *
     * <p>Its one reader is the trust boundary, which needs it to tell a package that leaves a dangling edge from
     * one that names a dead element and then takes the edge away again. The merge produces the second shape on
     * every rebase past a concurrent delete, so this is not an exotic case; see {@code CommitValidator}.
     */
    public static List<Edge> removedBy(AbstractOperation op) {
        List<Edge> edges = new ArrayList<>();
        if (op instanceof MReferenceMoveOperation || op instanceof FeatureMapMoveOperation) {
            return edges; // a reorder removes nothing
        }
        if (op instanceof MultiReferenceOperation m) {
            if (!m.isAdd()) {
                for (ModelElementId value : m.values()) {
                    edges.add(new Edge(m.featureName(), value, "reference"));
                }
            }
        } else if (op instanceof SingleReferenceOperation sr) {
            if (sr.oldValue() != null) {
                edges.add(new Edge(sr.featureName(), sr.oldValue(), "reference"));
            }
        } else if (op instanceof MapOperation mp) {
            if (mp.oldValue() != null) {
                if (mp.key() instanceof ModelElementId keyTarget) {
                    edges.add(new Edge(mp.featureName(), keyTarget, "map key"));
                }
                if (mp.oldValue().isReference()) {
                    edges.add(new Edge(mp.featureName(), mp.oldValue().reference(), "map value"));
                }
            }
        } else if (op instanceof FeatureMapOperation fm) {
            if (!fm.isAdd() && fm.entry() != null && fm.entry().isReference()) {
                edges.add(new Edge(fm.featureName(), fm.entry().value().reference(), "feature-map entry"));
            }
        }
        return edges;
    }

    /** Every edge {@code element} holds, through all four edge-bearing structures. */
    public static List<Edge> of(ModelElement element) {
        List<Edge> edges = new ArrayList<>();
        for (Map.Entry<String, List<ModelElementId>> ref : element.allReferences().entrySet()) {
            for (ModelElementId target : ref.getValue()) {
                edges.add(new Edge(ref.getKey(), target, "reference"));
            }
        }
        for (Map.Entry<String, List<FeatureMapEntry>> fm : element.allFeatureMaps().entrySet()) {
            for (FeatureMapEntry entry : fm.getValue()) {
                if (entry.isReference()) {
                    edges.add(new Edge(fm.getKey(), entry.value().reference(), "feature-map entry"));
                }
            }
        }
        for (Map.Entry<String, Map<Object, MapValue>> mf : element.allMaps().entrySet()) {
            for (Map.Entry<Object, MapValue> e : mf.getValue().entrySet()) {
                if (e.getKey() instanceof ModelElementId keyTarget) {
                    edges.add(new Edge(mf.getKey(), keyTarget, "map key"));
                }
                if (e.getValue() != null && e.getValue().isReference()) {
                    edges.add(new Edge(mf.getKey(), e.getValue().reference(), "map value"));
                }
            }
        }
        return edges;
    }
}
