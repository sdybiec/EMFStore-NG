package com.humanfactor.emf.repository.clientkit.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.FileNodes;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * {@link PresenceRollup} finds the structure nodes a peer's element lies within, so a Model Explorer row shows who is
 * inside it. The project: a folder holding a model whose library holds a writer by reference and a borrowed book through
 * a feature map, and a file beside the folder.
 */
class PresenceRollupTest {

    private static final ModelElementId ROOT = Structure.STRUCTURE_ROOT;
    private static final ModelElementId FOLDER = id("folder");
    private static final ModelElementId MODEL = id("model");
    private static final ModelElementId FILE = id("file");
    private static final ModelElementId LIBRARY = id("lib");
    private static final ModelElementId WRITER = id("w1");
    private static final ModelElementId BOOK = id("b1");

    /** As the EMF policy declares it: the feature map's member is containment, its group is not. */
    private static final ContainmentPolicy POLICY = ContainmentPolicy.of(Set.of("Library.writers", "Library.borrowedBooks"));

    private static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }

    private static InMemoryModelElement node(ModelElementId id, String type, ModelElementId container) {
        InMemoryModelElement node = new InMemoryModelElement(id, type);
        if (container != null) {
            node.references(Structure.CONTAINER).add(container);
        }
        return node;
    }

    private static InMemoryProject project() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(node(ROOT, "ProjectStructure", null));
        project.addElement(node(FOLDER, "Folder", ROOT));
        InMemoryModelElement model = node(MODEL, "Model", FOLDER);
        model.references(Structure.ROOT).add(LIBRARY);
        project.addElement(model);
        project.addElement(node(FILE, FileNodes.TYPE, ROOT));
        InMemoryModelElement library = new InMemoryModelElement(LIBRARY, "Library");
        library.references("writers").add(WRITER);
        library.featureMap("books").add(FeatureMapEntry.ref("borrowedBooks", BOOK));
        project.addElement(library);
        project.addElement(new InMemoryModelElement(WRITER, "Writer"));
        project.addElement(new InMemoryModelElement(BOOK, "Book"));
        return project;
    }

    @Test
    void anElementLiesWithinItsModelItsFoldersAndTheProjectRoot() {
        PresenceRollup rollup = PresenceRollup.of(project(), POLICY);

        assertEquals(List.of(MODEL, FOLDER, ROOT), rollup.placesOf(WRITER), "held by reference");
        assertEquals(List.of(MODEL, FOLDER, ROOT), rollup.placesOf(BOOK), "held through a feature map's member");
        assertEquals(List.of(MODEL, FOLDER, ROOT), rollup.placesOf(LIBRARY), "a model node holds its domain root");
        assertEquals(List.of(FOLDER, ROOT), rollup.placesOf(FOLDER), "a structure node lies within itself");
        assertEquals(List.of(), rollup.placesOf(id("not-here")), "an element this project does not hold");
    }

    /** Without the policy a model is flat, and only its root reaches the model's row. */
    @Test
    void theNeutralPolicyLeavesTheDomainFlat() {
        PresenceRollup rollup = PresenceRollup.of(project(), ContainmentPolicy.defaults());

        assertEquals(List.of(MODEL, FOLDER, ROOT), rollup.placesOf(LIBRARY));
        assertEquals(List.of(), rollup.placesOf(BOOK));
    }

    @Test
    void eachRowCountsThePeersWithinIt() {
        Instant now = Instant.now();
        List<Presence> peers = List.of(
                new Presence("alice", ModelElementId.fromString("b1#3"), now), // a caret on the book
                new Presence("bob", FOLDER, now),
                new Presence("carol", null, now),                               // at the project, no element
                new Presence("dave", id("not-here"), now),
                new Presence("erin", WRITER, now));

        Map<ModelElementId, List<String>> within = PresenceRollup.of(project(), POLICY).peersWithin(peers);

        assertEquals(List.of("alice", "erin"), within.get(MODEL));
        assertEquals(List.of("alice", "bob", "erin"), within.get(FOLDER));
        assertEquals(List.of("alice", "bob", "erin"), within.get(ROOT));
        assertFalse(within.containsKey(FILE), "nobody is in the file");
    }

    /** A structure whose containers loop must still answer, not spin. */
    @Test
    void aContainerLoopEnds() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(node(id("a"), "Folder", id("b")));
        project.addElement(node(id("b"), "Folder", id("a")));

        assertEquals(List.of(id("a"), id("b")), PresenceRollup.of(project, POLICY).placesOf(id("a")));
    }
}
