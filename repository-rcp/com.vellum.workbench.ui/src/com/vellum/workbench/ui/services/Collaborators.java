package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceLocation;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceManager;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceRollup;
import com.humanfactor.emf.repository.clientkit.sync.NameResolver;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/**
 * Who else is in a project, and where, in words: the rows of the Collaborators view.
 *
 * <p><b>Where is said the way the change trees say it.</b> A peer on a book reads "Book Dune in Library/Gutenberg
 * Library": the element named by {@link NameResolver}, so the item providers' labels apply, and the path of the
 * Model Explorer row that holds it ({@link PresenceRollup}). Each row also carries that row's id, so the view can
 * show it.
 *
 * <p><b>It says what it does not know.</b> A peer in a project that is not open here can be counted but not placed,
 * since placing them would mean opening the project for presence's sake, which presence never does. A peer on an
 * element this copy does not hold (one they created and have not committed) is on "something not in your copy yet".
 * A peer who has announced only the project is "in the project".
 *
 * <p>Built on the UI thread, in {@link PresenceService}'s refresh, because it reads the project.
 */
public final class Collaborators {

    /** A project someone else is in, and who. */
    public record InProject(String projectId, String projectName, List<Person> people) {

        public InProject {
            people = List.copyOf(people);
        }
    }

    /**
     * One other user: where they are in words, the Model Explorer row that holds that place ({@code null} for the
     * project row), and when they arrived there.
     */
    public record Person(String username, String where, ModelElementId place, Instant since) {
    }

    static final String IN_THE_PROJECT = "in the project";
    static final String NOT_OPEN_HERE = "in the project (open it here to see where)";
    static final String NOT_IN_YOUR_COPY = "on something not in your copy yet";

    private Collaborators() {
    }

    /**
     * Where each of {@code others} is.
     *
     * @param project the project as it is open here, or {@code null} when it is not open
     * @param rollup  what lies within what in {@code project}; {@code null} exactly when {@code project} is
     * @param pathOf  a structure node's path, as the Model Explorer shows it ({@code ""} for the project root)
     */
    public static List<Person> of(List<Presence> others, Project project, PresenceRollup rollup,
                                  Function<ModelElementId, String> pathOf) {
        NameResolver names = project == null ? null : NameResolver.forProject(project);
        List<Person> people = new ArrayList<>();
        for (Presence peer : others) {
            people.add(place(peer, project, rollup, names, pathOf));
        }
        people.sort(Comparator.comparing(Person::username));
        return people;
    }

    private static Person place(Presence peer, Project project, PresenceRollup rollup, NameResolver names,
                                Function<ModelElementId, String> pathOf) {
        ModelElementId element = peer.structureNode() == null ? null
                : PresenceLocation.parse(peer.structureNode()).element();
        if (element == null || PresenceManager.PROJECT_ROOT.equals(element) || Structure.STRUCTURE_ROOT.equals(element)) {
            return new Person(peer.username(), IN_THE_PROJECT, null, peer.since());
        }
        if (project == null) {
            return new Person(peer.username(), NOT_OPEN_HERE, null, peer.since());
        }
        List<ModelElementId> places = rollup.placesOf(element);
        if (places.isEmpty()) {
            return new Person(peer.username(), NOT_IN_YOUR_COPY, null, peer.since());
        }
        ModelElementId place = places.get(0);
        String path = pathOf.apply(place);
        String within = path == null || path.isBlank() ? "the project" : path;
        if (place.equals(element)) {
            return new Person(peer.username(), "at " + within, place, peer.since()); // a folder or a model itself
        }
        return new Person(peer.username(), names.nameOf(element) + " in " + within, place, peer.since());
    }
}
