package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceLocation;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceManager;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceRollup;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * The line the Commit and Update dialogs show when someone else is working where the changes land: "alice is working
 * in Shelf/Library right now, which these changes touch."
 *
 * <p><b>Why a hint and not a warning.</b> Nothing is wrong with committing next to someone. But it is the moment a
 * user would want to know they are about to hand a colleague a merge, or that the update they are taking comes from a
 * place someone is still changing, and nothing else in the dialog says so.
 *
 * <p><b>Which places count.</b> A change touches the elements it involves ({@link AbstractOperation#involvedModelElements},
 * the far end of a reference included), and each lies within its model and that model's folders
 * ({@link PresenceRollup}). A peer counts only when their <em>nearest</em> place, the model or folder they are
 * actually in, is one of those. Sharing only a parent folder, or only the project, is too coarse to act on, and a
 * line that is there every time stops being read.
 *
 * <p>Built on the UI thread, because the rollup reads the project.
 */
public final class PresenceHints {

    /** Which way the changes go: the user's own, or the server's coming in. */
    public enum Direction { OUTGOING, INCOMING }

    private PresenceHints() {
    }

    /**
     * The hint for {@code changes}, or {@code null} when nobody else is working where they land.
     *
     * @param pathOf a structure node's path, as the Model Explorer shows it
     */
    public static String of(Direction direction, List<AbstractOperation> changes, List<Presence> others,
                            PresenceRollup rollup, Function<ModelElementId, String> pathOf) {
        if (changes.isEmpty() || others.isEmpty() || rollup == null) {
            return null;
        }
        Set<ModelElementId> touched = new HashSet<>();
        for (AbstractOperation change : changes) {
            for (ModelElementId element : change.involvedModelElements()) {
                touched.addAll(rollup.placesOf(element));
            }
        }
        touched.remove(Structure.STRUCTURE_ROOT); // "somewhere in this project" is not a hint

        List<String[]> working = new ArrayList<>(); // {username, path}
        List<Presence> sorted = new ArrayList<>(others);
        sorted.sort(Comparator.comparing(Presence::username));
        for (Presence peer : sorted) {
            ModelElementId element = peer.structureNode() == null ? null
                    : PresenceLocation.parse(peer.structureNode()).element();
            if (element == null || PresenceManager.PROJECT_ROOT.equals(element)) {
                continue;
            }
            List<ModelElementId> places = rollup.placesOf(element);
            if (!places.isEmpty() && touched.contains(places.get(0))) {
                working.add(new String[] {peer.username(), pathOf.apply(places.get(0))});
            }
        }
        if (working.isEmpty()) {
            return null;
        }
        String where = direction == Direction.OUTGOING ? "which these changes touch" : "where these incoming changes land";
        if (working.size() == 1) {
            return working.get(0)[0] + " is working in " + working.get(0)[1] + " right now, " + where + ".";
        }
        List<String> named = working.stream().map(w -> w[0] + " (" + w[1] + ")").toList();
        return "Working right now " + (direction == Direction.OUTGOING ? "where these changes touch" : "where these "
                + "incoming changes land") + ": " + String.join(", ", named) + ".";
    }
}
