package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Attribute;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Feature;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Reference;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Repairs a neutral {@link Project} toward {@link Rubric} conformance at <b>ingress</b> — the "repair, don't reject"
 * seam of ADR 0013 — applying only the <b>deterministic, convergence-safe</b> subset of the schema's constraints:
 *
 * <ul>
 *   <li><b>reference and unique-attribute uniqueness</b> — duplicate values are dropped (first occurrence kept): for a
 *       reference always (matching EMF's {@code EReference} {@code EList} and the neutral model's reference semantics,
 *       finding&nbsp;#4), and for an attribute declared {@code unique} (mirroring {@code EAttribute.isUnique}). This is
 *       the {@link RubricLift} dedup, now applied at the {@code Project} level so it holds however the project was
 *       built; a non-unique attribute (the default) stays a bag and keeps its duplicates; and</li>
 *   <li><b>upper-bound clamping</b> — a multi-valued feature with more values than its declared {@code upper} is
 *       trimmed to the bound (excess dropped from the tail); a single-valued reference with more than one target is
 *       trimmed to one.</li>
 * </ul>
 *
 * <p>These are exactly the repairs that are safe to apply <em>before</em> a change is shared: each is a
 * <b>deterministic</b> function of the input, so every replica repairs identically and convergence is preserved
 * (ADR 0013 — repair only where the merge can see it). The <b>non-repairable</b> violations — a missing {@code required}
 * value, a {@code type-mismatch}, a bad enum literal or datatype pattern, a dangling reference — are deliberately left
 * intact: inventing or dropping them would be a lossy guess, so they belong to the read-only {@link RubricValidator}
 * and a later reject-posture seam (a pre-commit gate), not to ingress. Filling declared {@code default}s and coercing
 * scalar datatypes are further ingress repairs left as follow-ons (ADR 0013).
 *
 * <p>The repair is scoped to elements whose type is a class <b>local</b> to this Rubric, and to that class's declared
 * features; an unknown or imported type is left untouched — the same graceful degradation the lift and validator give.
 */
public final class RubricNormalizer {

    private final Rubric rubric;

    private RubricNormalizer(Rubric rubric) {
        this.rubric = rubric;
    }

    /** A normalizer that repairs against {@code rubric}. */
    public static RubricNormalizer of(Rubric rubric) {
        return new RubricNormalizer(rubric);
    }

    /**
     * Repairs {@code project} in place (dedup references, clamp multi-valued features to their upper bound) and returns
     * it for chaining. Idempotent — repairing an already-conformant project changes nothing.
     */
    public Project repair(Project project) {
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            if (element == null) {
                continue;
            }
            String className = localName(element.type());
            if (className == null || rubric.clazz(className).isEmpty()) {
                continue; // unknown or imported type: nothing local to repair against
            }
            for (Feature feature : rubric.effectiveFeatures(className)) {
                if (feature instanceof Reference reference) {
                    List<ModelElementId> refs = element.allReferences().get(reference.name());
                    if (refs != null && !refs.isEmpty()) {
                        dedup(refs);                  // references are unique
                        clamp(refs, reference.upper()); // single ref => upper 1; many => declared bound
                    }
                } else if (feature instanceof Attribute attribute && attribute.many()) {
                    List<Object> values = element.allMultiAttributes().get(attribute.name());
                    if (values != null) {
                        if (attribute.unique()) {
                            dedup(values); // a unique attribute is a set (mirrors EAttribute.isUnique)
                        }
                        clamp(values, attribute.upper()); // then clamp to the declared upper bound
                    }
                }
            }
        }
        return project;
    }

    /** Removes later duplicates in place, keeping the first occurrence of each value (stable). */
    private static <E> void dedup(List<E> list) {
        Set<E> seen = new HashSet<>();
        Iterator<E> it = list.iterator();
        while (it.hasNext()) {
            if (!seen.add(it.next())) {
                it.remove();
            }
        }
    }

    /** Trims {@code list} to at most {@code upper} values (dropping the tail); {@code upper == -1} means unbounded. */
    private static void clamp(List<?> list, int upper) {
        if (upper >= 0 && list.size() > upper) {
            list.subList(upper, list.size()).clear();
        }
    }

    private static String localName(String type) {
        if (type == null) {
            return null;
        }
        int colon = type.indexOf(':');
        return colon >= 0 ? type.substring(colon + 1) : type;
    }
}
