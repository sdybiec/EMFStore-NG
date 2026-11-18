package com.vellum.workbench.ui.session;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ProjectProjection;
import com.humanfactor.emf.repository.model.Project;
import java.util.ArrayList;
import java.util.List;

/**
 * <b>What the workbench's project spaces open over</b>, and the record of any space touched off its thread.
 *
 * <h2>Why a holder in this bundle</h2>
 * The workspace is built here, at start-up ({@code WorkbenchBootstrap}), and this bundle knows nothing of EMF. The
 * projection that opens a space as a live EMF model (the shared-model work's slice 2) belongs to the EMF bundle, and its
 * metamodels arrive later still, loaded on a background thread after the workbench is up. So the bootstrap installs
 * {@link #delegate()}, which forwards to whatever has been {@link #install installed} when each space opens, and the
 * EMF bundle installs the real projection when it starts. A space opened before that opens neutral, and stays neutral
 * for its life: a space cannot change what it holds.
 *
 * <h2>Breaches</h2>
 * A live model is confined to the display thread. An access from another thread is a race with the user's editing,
 * and is recorded here, so a test, or the diagnostics export, can ask whether any happened. Bounded, oldest kept:
 * the first breach is the one that says where the trouble starts.
 */
public final class WorkspaceProjections {

    private static final int KEPT = 100;
    private static volatile ProjectProjection installed = ProjectProjection.NEUTRAL;
    private static final List<IllegalStateException> BREACHES = new ArrayList<>();

    private static final ProjectProjection DELEGATE = new ProjectProjection() {
        @Override
        public Project project(Project base) {
            return installed.project(base);
        }

        @Override
        public void opened(ProjectSpace space) {
            installed.opened(space);
        }
    };

    private WorkspaceProjections() {
    }

    /**
     * Whether project spaces open as live models: <b>yes, unless {@code -Dvellum.structuredSpaces=false}</b>. The one
     * place the switch is read, so the projection that obeys it and the tests that assert its two modes cannot
     * disagree about what it says. Live models became the default once every path the shared-model work's plan named
     * had been driven with them on (slices 2 to 5, F1 and F2); the switch is kept as the way back, and the workbench
     * suite runs in both modes.
     */
    public static boolean liveSpaces() {
        return !"false".equalsIgnoreCase(System.getProperty("vellum.structuredSpaces", "true").trim());
    }

    /** The projection the workspace is given at start-up: whatever is installed when a space opens. */
    public static ProjectProjection delegate() {
        return DELEGATE;
    }

    /** Sets the projection spaces opened from now on go through; null restores the neutral one. */
    public static void install(ProjectProjection projection) {
        installed = projection == null ? ProjectProjection.NEUTRAL : projection;
    }

    /** Records an access to a live model from a thread other than the one it is confined to. */
    public static void breach(IllegalStateException breach) {
        synchronized (BREACHES) {
            if (BREACHES.size() < KEPT) {
                BREACHES.add(breach);
            }
        }
    }

    /** The breaches recorded so far, oldest first. */
    public static List<IllegalStateException> breaches() {
        synchronized (BREACHES) {
            return List.copyOf(BREACHES);
        }
    }
}
