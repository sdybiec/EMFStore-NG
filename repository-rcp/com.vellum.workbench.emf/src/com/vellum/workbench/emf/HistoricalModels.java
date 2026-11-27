package com.vellum.workbench.emf;

import com.vellum.workbench.ui.logging.PlatformLog;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.EContentAdapter;
import org.eclipse.emf.ecore.xmi.XMIResource;

/**
 * The past versions on their way into a generated editor, and the watch kept on them once they are there.
 *
 * <h2>Handed over, never fetched</h2>
 * A generated editor loads its model itself, in EMF's {@code createModel}, on the display thread, from the URI it is
 * given. For a past version that load would be a {@code checkoutVersion} round trip on the display thread, which is
 * what {@code DisplayThreadTransportCallsTest} exists to refuse and what {@code ReflectiveModelEditor#initHistorical}
 * refuses for the reflective editor. So {@code OpenVersionHandler} fetches the snapshot off the display thread as
 * before, {@link ModelEditorOpener#openHistorical} {@linkplain #offer offers} it under the version's {@code vellum:}
 * URI just before the editor opens, and {@link VellumLiveResourceFactory} {@linkplain #take takes} it. A historical
 * URI with nothing offered is refused, not fetched.
 *
 * <h2>Read-only, and a watch for what read-only does not stop</h2>
 * The opener marks the snapshot read-only in the editor's editing domain, which EMF's {@code Set}, {@code Add},
 * {@code Remove}, {@code Move} and {@code Replace} commands and its property sheet all honour. An editor's own code can
 * still change an object directly, past the domain. Nothing reaches the project either way, because a past version
 * has no recorder; but a change made there would show the user a history that never happened. So every snapshot in a
 * generated editor is {@linkplain #watch watched}: a change is counted, logged once, and visible to a test.
 */
public final class HistoricalModels {

    private static final PlatformLog LOG = PlatformLog.forClass(HistoricalModels.class);

    private static final Map<URI, XMIResource> OFFERED = new ConcurrentHashMap<>();

    private HistoricalModels() {
    }

    /** Makes {@code snapshot} the resource the next load of {@code uri} gets. */
    static void offer(URI uri, XMIResource snapshot) {
        OFFERED.put(uri, snapshot);
    }

    /** The snapshot offered for {@code uri}, removed so it is taken once; {@code null} when none was offered. */
    static XMIResource take(URI uri) {
        return OFFERED.remove(uri);
    }

    /** Withdraws an offer the editor did not take. */
    static void withdraw(URI uri) {
        OFFERED.remove(uri);
    }

    /** Watches {@code snapshot} for changes, shown in the editor {@code editorId}. */
    static void watch(Resource snapshot, String editorId) {
        if (Watch.of(snapshot) == null) {
            snapshot.eAdapters().add(new Watch(editorId));
        }
    }

    /** How many changes have been made to {@code snapshot}'s objects since it was watched; 0 when it is not watched. */
    public static int changes(Resource snapshot) {
        Watch watch = Watch.of(snapshot);
        return watch == null ? 0 : watch.changes;
    }

    /** Counts every change to an object of the snapshot, and logs the first. */
    private static final class Watch extends EContentAdapter {

        private final String editorId;
        private volatile int changes;

        Watch(String editorId) {
            this.editorId = editorId;
        }

        static Watch of(Resource resource) {
            for (Object adapter : resource.eAdapters()) {
                if (adapter instanceof Watch watch) {
                    return watch;
                }
            }
            return null;
        }

        @Override
        public void notifyChanged(Notification notification) {
            super.notifyChanged(notification); // keeps the watch on objects added below
            if (notification.isTouch() || !(notification.getNotifier() instanceof EObject)) {
                return; // the resource's own state (its URI, its set, modified) is not the history
            }
            if (changes++ == 0) {
                LOG.warn("A past version was changed in " + editorId + ", which bypassed the read-only editing domain."
                        + " The change is in that editor only: a past version has no recorder, so nothing reached the"
                        + " project, but what the editor now shows is not the version. Close it and open the version"
                        + " again.");
            }
        }
    }
}
