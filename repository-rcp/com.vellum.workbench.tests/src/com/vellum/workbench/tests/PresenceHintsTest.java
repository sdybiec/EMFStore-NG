package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceManager;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceRollup;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.vellum.workbench.ui.services.PresenceHints;
import com.vellum.workbench.ui.services.PresenceHints.Direction;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/**
 * <b>The Commit and Update dialogs say who is working right now where the changes land.</b> The project: a folder
 * {@code Shelf} holding two models, {@code One} (books b1, b2) and {@code Two} (book b3).
 */
public final class PresenceHintsTest {

    private static final Instant NOW = Instant.parse("2026-11-20T15:00:00Z");
    private static final ModelElementId SHELF = id("shelf");
    private static final ModelElementId ONE = id("one");
    private static final ModelElementId TWO = id("two");

    private static final Map<ModelElementId, String> PATHS = Map.of(SHELF, "Shelf", ONE, "Shelf/One", TWO, "Shelf/Two");

    private final InMemoryProject project = project();
    private final PresenceRollup rollup = PresenceRollup.of(project, ContainmentPolicy.of(Set.of("Library.books")));

    private static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }

    private static InMemoryModelElement node(ModelElementId id, String type, ModelElementId container) {
        InMemoryModelElement node = new InMemoryModelElement(id, type);
        node.references(Structure.CONTAINER).add(container);
        return node;
    }

    private static InMemoryProject project() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(new InMemoryModelElement(Structure.STRUCTURE_ROOT, "ProjectStructure"));
        project.addElement(node(SHELF, "Folder", Structure.STRUCTURE_ROOT));
        for (String[] model : new String[][] {{"one", "lib1", "b1", "b2"}, {"two", "lib2", "b3"}}) {
            InMemoryModelElement modelNode = node(id(model[0]), "Model", SHELF);
            modelNode.references(Structure.ROOT).add(id(model[1]));
            project.addElement(modelNode);
            InMemoryModelElement library = new InMemoryModelElement(id(model[1]), "Library");
            for (int i = 2; i < model.length; i++) {
                library.references("books").add(id(model[i]));
                project.addElement(new InMemoryModelElement(id(model[i]), "Book"));
            }
            project.addElement(library);
        }
        return project;
    }

    private static List<AbstractOperation> retitle(String book) {
        return List.of(new AttributeOperation(id(book), "title", "Old", "New"));
    }

    private String hint(Direction direction, List<AbstractOperation> changes, Presence... others) {
        return PresenceHints.of(direction, changes, List.of(others), rollup, PATHS::get);
    }

    @Test
    public void aPeerInTheModelTheChangesTouchIsNamed() {
        Presence alice = new Presence("alice", id("b1#7"), NOW);
        assertEquals("alice is working in Shelf/One right now, which these changes touch.",
                hint(Direction.OUTGOING, retitle("b2"), alice));
        assertEquals("alice is working in Shelf/One right now, where these incoming changes land.",
                hint(Direction.INCOMING, retitle("b2"), alice));
    }

    /** Only the place a peer is actually in counts; sharing the folder above two models is too coarse to act on. */
    @Test
    public void aPeerInAnotherModelOfTheSameFolderIsNotNamed() {
        assertNull(hint(Direction.OUTGOING, retitle("b2"), new Presence("bob", id("b3"), NOW)));
    }

    /** A peer at the folder row is in the folder, and the changes are inside it. */
    @Test
    public void aPeerAtAFolderTheChangesAreInIsNamed() {
        assertEquals("bob is working in Shelf right now, which these changes touch.",
                hint(Direction.OUTGOING, retitle("b2"), new Presence("bob", SHELF, NOW)));
    }

    @Test
    public void aPeerSomewhereInTheProjectIsNotAHint() {
        assertNull(hint(Direction.OUTGOING, retitle("b2"), new Presence("carol", PresenceManager.PROJECT_ROOT, NOW)));
        assertNull(hint(Direction.OUTGOING, retitle("b2"), new Presence("carol", null, NOW)));
    }

    @Test
    public void severalPeersAreListedInNameOrder() {
        assertEquals("Working right now where these changes touch: alice (Shelf/One), dave (Shelf/One).",
                hint(Direction.OUTGOING, retitle("b2"),
                        new Presence("dave", ONE, NOW), new Presence("alice", id("b1"), NOW)));
    }

    @Test
    public void nothingToSayWithoutChangesOrPeers() {
        assertNull(hint(Direction.OUTGOING, List.of(), new Presence("alice", id("b1"), NOW)));
        assertNull(hint(Direction.OUTGOING, retitle("b2")));
    }
}
