package com.humanfactor.emf.repository.build;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.model.ModelElement;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * A canary over {@link ModelElement}'s edge-bearing accessors: fails when the model grows a new way to hold a
 * reference, so that the code whose contract is "every edge" is updated deliberately rather than discovered
 * later by a defect.
 *
 * <p><b>Why this exists.</b> An element can be referenced through more than one structure, and each time a new
 * one was added the code that was supposed to find <i>all</i> of them was not extended. Four separate places
 * ended up walking {@code allReferences()} alone while promising completeness:
 *
 * <ul>
 *   <li>{@code ReferentialIntegrityConstraint} — "every reference target must exist";</li>
 *   <li>{@code ApiChangeRecorder.delete} — "every reference elsewhere in the model that names the deleted
 *       element is scrubbed first";</li>
 *   <li>{@code Merger.scrubDanglingReferences} — "removes every reference value that names an element no longer
 *       present";</li>
 *   <li>{@code StructuredEmfRepository.diff} — which resources the sync loop reports as changed.</li>
 * </ul>
 *
 * <p>All four were written when references were the only edge, and none learned about feature maps or keyed
 * maps. They were also each other's only backstop — a scrub that misses an edge is normally caught by a checker
 * that looks for it — so sharing one blind spot meant none could reveal the others. The defect that surfaced was
 * a well-behaved single-user delete leaving a dangling reference that the system reported as clean.
 *
 * <p><b>What this catches, and what it does not.</b> It catches the *originating* event: a new edge-bearing
 * accessor appearing on {@code ModelElement}. It cannot verify that any particular walker handles it — those are
 * behavioural checks and live beside each walker, in its own module. What this does is make the addition
 * impossible to make silently, and point at the query that finds the code to update. It also will not notice a
 * brand-new reference-carrying *type* that no accessor exposes; that is a narrower hazard, and stated here rather
 * than papered over.
 */
class EveryEdgeBearingFeatureIsKnownTest {

    /**
     * Types that can carry a {@code ModelElementId}, and therefore make an accessor exposing them an edge. Kept
     * explicit because it is short and because the alternative — inferring reachability generically — would be a
     * far more elaborate check whose own correctness nobody would want to audit.
     */
    private static final List<String> REFERENCE_CARRYING = List.of("ModelElementId", "MapValue", "FeatureMapEntry");

    /**
     * The edge-bearing accessors as of this writing. Adding to this set is the deliberate act the class exists to
     * force; the failure message says what else must change alongside it.
     */
    private static final Set<String> KNOWN = new TreeSet<>(Set.of(
        "allReferences",     // Map<String, List<ModelElementId>>
        "allMaps",           // Map<String, Map<Object, MapValue>>   — key AND value can be an id
        "allFeatureMaps"));  // Map<String, List<FeatureMapEntry>>   — entry value can be an id

    @Test
    void theSetOfEdgeBearingAccessorsIsUnchanged() {
        Set<String> found = new TreeSet<>();
        for (Method m : ModelElement.class.getMethods()) {
            if (m.getParameterCount() != 0) {
                continue; // an accessor over the whole element, not a per-feature lookup like references(String)
            }
            String signature = m.getGenericReturnType().getTypeName();
            // A generic container, not a bare value: `id()` returns a ModelElementId, but that is the element's
            // own identity rather than an outgoing edge, and scrubbing or validating it would be nonsense. The
            // first run of this check flagged it, which is the distinction being drawn here.
            boolean isCollectionView = signature.contains("Map<") || signature.contains("List<");
            if (isCollectionView && REFERENCE_CARRYING.stream().anyMatch(signature::contains)) {
                found.add(m.getName());
            }
        }
        assertEquals(KNOWN, found,
            "ModelElement's edge-bearing accessors changed.\n"
                + "  An element can now be referenced through a structure that code walking the model may not "
                + "know about.\n"
                + "  Before updating the expected set here, check every place whose contract is \"every "
                + "reference/edge\":\n"
                + "    grep -rn 'allFeatureMaps()' --include=*.java */src/main\n"
                + "  and confirm each one handles the new structure. Historically four such places did not, and "
                + "because\n"
                + "  they shared the omission none of them could reveal it — see this class's javadoc.");
    }

    /** A per-feature lookup takes a feature name; the completeness hazard is in the whole-element views. */
    @Test
    void perFeatureLookupsAreNotMistakenForWholeElementViews() {
        for (Method m : ModelElement.class.getMethods()) {
            if (KNOWN.contains(m.getName())) {
                assertEquals(0, m.getParameterCount(),
                    m.getName() + " is expected to be a whole-element view, taking no feature name");
            }
        }
    }
}
