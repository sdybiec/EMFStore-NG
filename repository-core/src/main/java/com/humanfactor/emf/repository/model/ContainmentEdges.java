package com.humanfactor.emf.repository.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Every containment edge an element carries, across <b>all four</b> structures that can hold one.
 *
 * <h2>Why this is a shared walk and not a loop at each call site</h2>
 * An element can hold a {@link ModelElementId} as a plain reference, as a {@link FeatureMapEntry} value, as a
 * {@link MapValue} in a keyed map, or as the <em>key</em> of a keyed map — which is what
 * {@code EveryEdgeBearingFeatureIsKnownTest} exists to say, having been written after four separate walkers
 * each promised "every edge" and each read references alone. {@code ReferentialIntegrityConstraint} carries the
 * measurement: three of its four paths dangled silently. A containment walk has exactly the same four paths
 * and exactly the same way to get it wrong, so it is written once here and consumed rather than repeated.
 *
 * <p>All four are reachable in EMF: {@code EmfMaps} already tests {@code isContainment()} on both the value and
 * the <em>key</em> reference of a map feature, and {@code EmfFeatureMaps} on a feature-map member. The map-key
 * case is the one most easily forgotten, because a key does not look like an edge until you remember this model
 * permits element-valued keys.
 *
 * <h2>A feature map's entries are owned by their group or by their member</h2>
 * A feature map is stored under its <em>group</em> ({@code Library.books}), and each entry names the <em>member</em>
 * it was added through ({@code borrowedBooks}). EMF declares containment on the member: the group is an attribute,
 * and a group may mix containment members with plain cross-references. So {@code EcoreContainmentPolicy}, which
 * reads {@code EReference.isContainment()}, declares the member and never the group. This walk used to ask only
 * about the group, and so found no containment through any EMF feature map at all: a library's borrowed books had
 * no container, the integrity checks could not see one contained twice, and deleting the library left them behind
 * as roots. An entry is now an edge when the policy declares either its group or its member. The group is how
 * {@code RubricContainmentPolicy} says it, declaring a whole map once any member contains, and how a policy written
 * by hand for a map says it; the member is how {@code EcoreContainmentPolicy} says it. Under a member-declaring
 * policy a cross-reference member of a mixed group stays a cross-reference. The edge is reported under the group,
 * because that is where the entry is held and where a consumer would remove it from.
 *
 * <h2>Occurrences, not distinct children</h2>
 * The returned list preserves duplicates. A child listed twice under one containment feature is two edges, and
 * a consumer counting containers has to see both — EMF cannot represent it (adding a contained object again
 * moves it), so it is precisely the kind of state that arrives only from a merge or a hand-built package.
 */
public final class ContainmentEdges {

    private ContainmentEdges() {
    }

    /** One containment edge: {@code parent.feature -> child}, held {@code via} one of the four structures. */
    public record Edge(ModelElementId parent, String feature, ModelElementId child, String via) {

        /** {@code parent.feature -> child (via)}, the form used in violation messages. */
        public String describe() {
            return parent + "." + feature + " -> " + child + " (" + via + ")";
        }
    }

    /** Every containment edge out of {@code element}, in a deterministic order, duplicates preserved. */
    public static List<Edge> outgoing(ModelElement element, ContainmentPolicy policy) {
        List<Edge> edges = new ArrayList<>();
        ModelElementId parent = element.id();
        // The owning type, so the policy can answer per declaration rather than per name (ADR 0018 §5-B). It
        // may be null -- the contract on ModelElement.type() says so -- and the policy falls back to the
        // collapsed answer for a null, which over-owns rather than stranding a child.
        String type = element.type();

        for (Map.Entry<String, List<ModelElementId>> ref : element.allReferences().entrySet()) {
            if (!policy.isContainment(type, ref.getKey())) {
                continue;
            }
            for (ModelElementId child : ref.getValue()) {
                add(edges, parent, ref.getKey(), child, "reference");
            }
        }
        for (Map.Entry<String, List<FeatureMapEntry>> fm : element.allFeatureMaps().entrySet()) {
            // The group, or each entry's member: see "A feature map's entries" above.
            boolean wholeGroup = policy.isContainment(type, fm.getKey());
            for (FeatureMapEntry entry : fm.getValue()) {
                if (entry.isReference() && (wholeGroup || policy.isContainment(type, entry.feature()))) {
                    add(edges, parent, fm.getKey(), entry.value().reference(), "feature-map entry");
                }
            }
        }
        for (Map.Entry<String, Map<Object, MapValue>> mf : element.allMaps().entrySet()) {
            if (!policy.isContainment(type, mf.getKey())) {
                continue;
            }
            for (Map.Entry<Object, MapValue> e : mf.getValue().entrySet()) {
                if (e.getKey() instanceof ModelElementId keyChild) {
                    add(edges, parent, mf.getKey(), keyChild, "map key");
                }
                if (e.getValue() != null && e.getValue().isReference()) {
                    add(edges, parent, mf.getKey(), e.getValue().reference(), "map value");
                }
            }
        }
        return edges;
    }

    /** Every containment edge in {@code project}, parents in the project's own element order. */
    public static List<Edge> all(Project project, ContainmentPolicy policy) {
        List<Edge> edges = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            if (element != null) {
                edges.addAll(outgoing(element, policy));
            }
        }
        return edges;
    }

    private static void add(List<Edge> edges, ModelElementId parent, String feature, ModelElementId child,
                            String via) {
        if (child != null) {
            edges.add(new Edge(parent, feature, child, via));
        }
    }
}
