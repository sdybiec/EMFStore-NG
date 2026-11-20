package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceManager;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceRollup;
import com.humanfactor.emf.repository.clientkit.sync.NameResolver;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.vellum.workbench.ui.services.Collaborators;
import com.vellum.workbench.ui.services.Collaborators.Person;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/**
 * <b>Where each collaborator is, in words, and which Model Explorer row holds it.</b> The rows of the Collaborators
 * view. The project: a folder {@code Shelf} holding a model {@code Library} whose library holds a borrowed book through
 * a feature map's member, as an EMF library does.
 */
public final class CollaboratorsTest {

    private static final Instant SINCE = Instant.parse("2026-11-20T14:00:00Z");
    private static final ModelElementId FOLDER = ModelElementId.fromString("folder");
    private static final ModelElementId MODEL = ModelElementId.fromString("model");
    private static final ModelElementId LIBRARY = ModelElementId.fromString("lib");
    private static final ModelElementId BOOK = ModelElementId.fromString("b1");

    private static final Map<ModelElementId, String> PATHS =
            Map.of(Structure.STRUCTURE_ROOT, "", FOLDER, "Shelf", MODEL, "Shelf/Library");

    private final InMemoryProject project = project();
    private final PresenceRollup rollup =
            PresenceRollup.of(project, ContainmentPolicy.of(Set.of("Library.borrowedBooks")));

    private static InMemoryProject project() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(new InMemoryModelElement(Structure.STRUCTURE_ROOT, "ProjectStructure"));
        InMemoryModelElement folder = new InMemoryModelElement(FOLDER, "Folder");
        folder.references(Structure.CONTAINER).add(Structure.STRUCTURE_ROOT);
        project.addElement(folder);
        InMemoryModelElement model = new InMemoryModelElement(MODEL, "Model");
        model.references(Structure.CONTAINER).add(FOLDER);
        model.references(Structure.ROOT).add(LIBRARY);
        project.addElement(model);
        InMemoryModelElement library = new InMemoryModelElement(LIBRARY, "Library");
        library.featureMap("books").add(FeatureMapEntry.ref("borrowedBooks", BOOK));
        project.addElement(library);
        InMemoryModelElement book = new InMemoryModelElement(BOOK, "Book");
        book.setAttribute("title", "Dune");
        project.addElement(book);
        return project;
    }

    private Person only(Presence peer) {
        List<Person> people = Collaborators.of(List.of(peer), project, rollup, PATHS::get);
        assertEquals(1, people.size());
        return people.get(0);
    }

    /** On an element of a model: named as the change trees name it, in the path of the model that holds it. */
    @Test
    public void aPeerOnABookIsNamedInTheModelThatHoldsIt() {
        Person alice = only(new Presence("alice", ModelElementId.fromString("b1#4"), SINCE)); // a caret on it

        assertEquals(NameResolver.forProject(project).nameOf(BOOK) + " in Shelf/Library", alice.where());
        assertEquals("the Model Explorer row to reveal", MODEL, alice.place());
        assertEquals(SINCE, alice.since());
    }

    @Test
    public void aPeerOnAFolderIsAtItsPath() {
        Person bob = only(new Presence("bob", FOLDER, SINCE));
        assertEquals("at Shelf", bob.where());
        assertEquals(FOLDER, bob.place());
    }

    /** Selecting a project row announces the manager's project-root marker, which is no element of any model. */
    @Test
    public void aPeerAtTheProjectIsInTheProject() {
        for (ModelElementId root : new ModelElementId[] {PresenceManager.PROJECT_ROOT, null}) {
            Person carol = only(new Presence("carol", root, SINCE));
            assertEquals("in the project", carol.where());
            assertNull(carol.place());
        }
    }

    /** One they created and have not committed: this copy cannot place it, and says so rather than guessing. */
    @Test
    public void aPeerOnSomethingThisCopyLacksSaysSo() {
        Person dave = only(new Presence("dave", ModelElementId.fromString("not-here"), SINCE));
        assertEquals("on something not in your copy yet", dave.where());
        assertNull(dave.place());
    }

    /** A project not open here is never opened to place someone in it. */
    @Test
    public void aProjectNotOpenHereCountsPeersWithoutPlacingThem() {
        List<Person> people = Collaborators.of(List.of(new Presence("erin", BOOK, SINCE)), null, null, PATHS::get);
        assertEquals("in the project (open it here to see where)", people.get(0).where());
        assertNull(people.get(0).place());
    }

    @Test
    public void peopleAreInNameOrder() {
        List<Person> people = Collaborators.of(List.of(new Presence("zoe", FOLDER, SINCE),
                new Presence("amy", MODEL, SINCE)), project, rollup, PATHS::get);
        assertEquals(List.of("amy", "zoe"), people.stream().map(Person::username).toList());
        assertEquals("at Shelf/Library", people.get(0).where());
    }
}
