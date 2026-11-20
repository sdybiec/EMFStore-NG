package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.model.ContainmentEdges;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.FileNodes;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Where in a project's tree each peer is: the structure nodes (a model, a file, the folders above them, the project's
 * root) that the element a peer has announced lies within.
 *
 * <p><b>Why a peer has to be rolled up.</b> A peer used to announce only a structure node, picked in the Model
 * Explorer, so a row matched a peer exactly. Editors now announce the element selected in them, a Book deep inside a
 * library, and a Model Explorer row would no longer see anyone. So each row shows who is <em>within</em> it: at it, or
 * at anything it holds. The model's row shows a peer on one of its books; its folders show them too; so does the
 * project.
 *
 * <p><b>How an element finds its model.</b> Structure nodes name their container ({@link Structure#CONTAINER}), and a
 * model node names its domain root ({@link Structure#ROOT}). Inside a model, containment is the metamodel's, so it
 * comes from a {@link ContainmentPolicy}. References and keyed maps are read the way {@link ContainmentEdges} reads
 * them. A feature map is read by each entry's <em>member</em> feature: a library holds its borrowed books through the
 * {@code borrowedBooks} member of its {@code books} group, and the policy declares the member as containment, not the
 * group.
 *
 * <p>An element this project does not hold (one a peer created and has not committed, one deleted here) lies within
 * nothing; the project's own row still counts that peer. Built once per structural version of the project; it reads
 * the project, so it is built on the thread that owns it.
 */
public final class PresenceRollup {

    /** The reserved structure types, as the structured project routes them. */
    private static final Set<String> STRUCTURE_TYPES = Set.of("ProjectStructure", "Folder", "Model", FileNodes.TYPE);

    private final Map<ModelElementId, ModelElementId> within;
    private final Set<ModelElementId> structureNodes;

    private PresenceRollup(Map<ModelElementId, ModelElementId> within, Set<ModelElementId> structureNodes) {
        this.within = within;
        this.structureNodes = structureNodes;
    }

    /** Indexes {@code project}: each element against what it lies directly within. */
    public static PresenceRollup of(Project project, ContainmentPolicy policy) {
        Objects.requireNonNull(policy, "policy");
        Map<ModelElementId, ModelElementId> within = new HashMap<>();
        Set<ModelElementId> structureNodes = new HashSet<>();
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            if (element == null) {
                continue;
            }
            if (STRUCTURE_TYPES.contains(element.type())) {
                structureNodes.add(id);
                List<ModelElementId> container = element.references(Structure.CONTAINER);
                if (!container.isEmpty() && container.get(0) != null) {
                    within.put(id, container.get(0));
                }
                for (ModelElementId root : element.references(Structure.ROOT)) {
                    within.putIfAbsent(root, id); // a model node holds its domain root
                }
                continue;
            }
            for (ContainmentEdges.Edge edge : ContainmentEdges.outgoing(element, policy)) {
                within.putIfAbsent(edge.child(), id);
            }
            for (Map.Entry<String, List<FeatureMapEntry>> map : element.allFeatureMaps().entrySet()) {
                for (FeatureMapEntry entry : map.getValue()) {
                    if (entry.isReference() && policy.isContainment(element.type(), entry.feature())) {
                        within.putIfAbsent(entry.value().reference(), id);
                    }
                }
            }
        }
        return new PresenceRollup(within, structureNodes);
    }

    /**
     * The structure nodes {@code element} lies within, nearest first and ending at the project's root, including
     * {@code element} itself when it is one. Empty for an element the project does not hold.
     */
    public List<ModelElementId> placesOf(ModelElementId element) {
        List<ModelElementId> places = new ArrayList<>();
        Set<ModelElementId> seen = new HashSet<>();
        for (ModelElementId at = element; at != null && seen.add(at); at = within.get(at)) {
            if (structureNodes.contains(at)) {
                places.add(at);
            }
        }
        return places;
    }

    /**
     * For each structure node, the peers within it, sorted by name: everyone in {@code peers} whose announced element
     * lies at or under it. A peer present at the project with no element lies within nothing here.
     */
    public Map<ModelElementId, List<String>> peersWithin(List<Presence> peers) {
        Map<ModelElementId, Set<String>> within = new LinkedHashMap<>();
        for (Presence peer : peers) {
            if (peer.structureNode() == null) {
                continue;
            }
            ModelElementId at = PresenceLocation.parse(peer.structureNode()).element();
            for (ModelElementId place : placesOf(at)) {
                within.computeIfAbsent(place, node -> new TreeSet<>()).add(peer.username());
            }
        }
        Map<ModelElementId, List<String>> result = new LinkedHashMap<>();
        within.forEach((node, users) -> result.put(node, List.copyOf(users)));
        return Map.copyOf(result);
    }
}
