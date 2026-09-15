package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Clazz;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Feature;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.FeatureMap;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Member;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Reference;
import com.humanfactor.emf.repository.model.ContainmentPolicy;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Derives a {@link ContainmentPolicy} from a {@link Rubric} — {@code "containment": true} on a reference, and on a
 * feature-map member, which is where the grammar puts ownership for mixed content.
 *
 * <p>The Ecore counterpart is {@code EcoreContainmentPolicy}, and the two answer the same question from the two
 * metamodel languages this kit binds. Rubric is the easier case of the two: the policy keys on a feature
 * <b>name</b> and a Rubric feature <em>is</em> named, so nothing has to be approximated — unlike generic JSON-LD,
 * which records ownership per element and therefore cannot answer at all.
 *
 * <h2>Both structures, because the grammar uses both</h2>
 * A {@code ref} feature with {@code containment} is the obvious one. The other is a {@code featureMap} whose
 * members include a containment {@code ref} or a {@code wildcard} — open content <em>is</em> containment, which the
 * grammar note states and {@code RubricProjectLift} implements by grafting the child in. The feature-map case is
 * the one a reader skips, and skipping it is not harmless: the map feature's name is what a delete cascade and the
 * containment invariants key on, so a policy that omitted it would call a paragraph's mixed content a set of
 * cross-references and leave its bold runs behind. That defect had to be fixed in {@code JsonLdEditor.remove} for
 * exactly this reason, and deriving the policy without the feature-map branch would reintroduce it one layer up.
 *
 * <h2>Per name, not per class — the same lossy collapse, in the same direction</h2>
 * Two classes may declare the same feature name and disagree about containment. As in Ecore, the collapse is in
 * the <b>owning</b> direction: a name that is containment anywhere is containment everywhere. That is the safe
 * side for every consumer — treating an edge as owned keeps a child inside its parent's delete closure, where the
 * opposite error strands it silently. The cost is that a metamodel reusing one name for both a containment and a
 * cross-reference gets the cross-reference treated as owned.
 */
public final class RubricContainmentPolicy {

    private RubricContainmentPolicy() {
    }

    /** The containment feature names declared anywhere in {@code rubric}. */
    public static ContainmentPolicy of(Rubric rubric) {
        Set<String> containment = new LinkedHashSet<>();
        for (Clazz clazz : rubric.classes().values()) {
            for (Feature feature : clazz.features().values()) {
                if (holdsChildren(feature)) {
                    containment.add(feature.name());
                }
            }
        }
        return ContainmentPolicy.of(containment);
    }

    /** Whether this feature owns what it points at, across both structures that can. */
    private static boolean holdsChildren(Feature feature) {
        if (feature instanceof Reference reference) {
            return reference.containment();
        }
        if (feature instanceof FeatureMap map) {
            for (Member member : map.members().values()) {
                // A wildcard admits open content, and open content is contained by the map that holds it.
                if (member instanceof Member.Wildcard
                        || (member instanceof Member.Ref ref && ref.containment())) {
                    return true;
                }
            }
        }
        return false; // an attribute holds datatypes, and a non-containment ref points without owning
    }
}
