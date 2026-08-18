package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Attribute;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Clazz;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Feature;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Reference;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;

/**
 * Derives a {@link FeatureConflictPolicy} from a {@link Rubric} — the "schema drives the conflict policy" dividend
 * ({@code docs/design/rubric-metamodel-grammar.md}). {@link FeatureConflictPolicy} deliberately leaves metamodel
 * derivation out of core to stay a plain value; a Rubric is exactly the metamodel to derive it from, in this module.
 *
 * <p>For each multi-valued feature the mapping is direct: a feature declared {@code "unordered"} (or structurally
 * {@code ordered: false}) becomes {@link FeatureConflictPolicy.Builder#unordered}; a feature declared
 * {@code "keyed:<attr>"} becomes {@link FeatureConflictPolicy.Builder#keyedBy}. {@code "ordered"} is the default and
 * needs no entry; {@code "join:<lattice>"} is a {@code JoinMergePolicy} concern, not this, and is left ordered here.
 * The policy is keyed by feature <em>name</em> (as operations are), so same-named features across classes share one
 * entry — an intrinsic property of {@link FeatureConflictPolicy}.
 */
public final class RubricConflictPolicy {

    private RubricConflictPolicy() {
    }

    /** The conflict policy implied by {@code rubric}'s per-feature ordering and {@code conflict} declarations. */
    public static FeatureConflictPolicy of(Rubric rubric) {
        FeatureConflictPolicy.Builder builder = FeatureConflictPolicy.builder();
        for (Clazz clazz : rubric.classes().values()) {
            for (Feature feature : clazz.features().values()) {
                apply(builder, feature);
            }
        }
        return builder.build();
    }

    private static void apply(FeatureConflictPolicy.Builder builder, Feature feature) {
        boolean many;
        boolean ordered;
        if (feature instanceof Attribute a) {
            many = a.many();
            ordered = a.ordered();
        } else if (feature instanceof Reference r) {
            many = r.many();
            ordered = r.ordered();
        } else {
            return; // a feature map is inherently ordered mixed content — no relaxation applies
        }
        if (!many) {
            return; // ordering / keying only matter for a multi-valued list
        }
        String conflict = feature.conflict();
        if ("unordered".equals(conflict) || !ordered) {
            builder.unordered(feature.name());
        } else if (conflict != null && conflict.startsWith("keyed:")) {
            builder.keyedBy(feature.name(), conflict.substring("keyed:".length()));
        }
        // "ordered" / "join:…" / none → leave the default (ordered)
    }
}
