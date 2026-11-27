package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ProjectProjection;
import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.vellum.workbench.ui.logging.PlatformLog;
import com.vellum.workbench.ui.session.WorkspaceProjections;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.swt.widgets.Display;

/**
 * <b>Opens the workbench's project spaces as live EMF models</b> (the shared-model work's slice 2): a project whose
 * models' metamodels are registered opens as a {@link StructuredEmfProject}, its structure neutral and each
 * metamodel's elements in a live resource; any other opens neutral, as before.
 *
 * <p><b>On unless {@code -Dvellum.structuredSpaces=false}</b> ({@link WorkspaceProjections#liveSpaces}). It was off
 * while the work it enables was built: editors edited copies until slices 3 and 4, and the threading audit found the
 * sync code touching spaces from its workers until slice 2b. It became the default once every path the plan named had
 * been driven with it on, in strict confinement too; the switch is kept as the way back.
 *
 * <p><b>Its model work runs on the display thread.</b> {@link #opened} installs a runner that hops there
 * ({@code ProjectSpace#useModelThread}), so the sync code's model work goes to the display thread while its round
 * trips stay on the worker that waits for them.
 *
 * <p><b>Confined to the display thread once open.</b> Built on whatever thread opens it, often the auto-update's
 * opener or a progress dialog's worker, and then confined: any later access from another thread is logged and
 * recorded in {@link WorkspaceProjections#breaches()}. Under {@code -Dvellum.confinement=report} it is also printed
 * with its stack to standard error, where a test run's output can be searched for it; under {@code strict}, also
 * thrown. {@code report} was added because the platform log was no place to look. Until
 * {@code WhatPlatformLogWritesReachesTheLogFileTest}, no warning logged through {@code PlatformLog} reached the
 * workspace {@code .log} at all: Equinox's log writer takes only errors from a logger not named as its own, so an
 * audit that found no breach there proved nothing. The warning, and its stack, now reach the log. {@code report}
 * stays, because a fixed prefix on standard error is easier to search in a test run's output.
 *
 * <p><b>Which metamodels.</b> Those the project's own {@code Model} nodes name, first, so their types win any
 * collision; then every other registered metamodel, so a model added later with another one still routes to a live
 * resource. A {@code Model} node naming a metamodel that is not registered leaves its elements neutral.
 */
final class StructuredSpaces implements ProjectProjection {

    private static final PlatformLog LOG = PlatformLog.forClass(StructuredSpaces.class); // ADR 0010

    private final MetamodelRegistry registry;

    StructuredSpaces(MetamodelRegistry registry) {
        this.registry = registry;
    }

    static boolean enabled() {
        return WorkspaceProjections.liveSpaces(); // on unless -Dvellum.structuredSpaces=false
    }

    @Override
    public Project project(Project base) {
        if (!enabled()) {
            return base;
        }
        List<EPackage> metamodels = metamodelsOf(base);
        return metamodels.isEmpty() ? base : StructuredEmfProject.of(base, metamodels);
    }

    @Override
    public void opened(ProjectSpace space) {
        EditorsOfRemovedProjects.ensureInstalled(); // in either mode: a removed project's editors close with it
        Display display = Display.getDefault();
        if (space.project() instanceof StructuredEmfProject structured && display != null) {
            structured.confine(display.getThread(), StructuredSpaces::breached);
            space.useModelThread(work -> onDisplayThread(display, work));
            space.markShownLive(); // its editors show the live model, so its gateways use the finer gate (F2)
        }
    }

    /**
     * Runs {@code work} on the display thread and waits for it: inline when already there, else a {@code syncExec}.
     * The sync code marks its model work and keeps its round trips where they were, so a commit's wait for the
     * server stays on its worker and only the model work hops (slice 2b; see {@code ProjectSpace#useModelThread}).
     *
     * <p>A {@code syncExec} waits for the display thread to run it, so it needs that thread to be pumping events, not
     * blocked. Every worker that reaches here runs under a forking progress dialog or {@code busyCursorWhile}, both
     * of which pump while they wait; a display thread that joined a worker without pumping would deadlock here.
     */
    private static void onDisplayThread(Display display, Runnable work) {
        if (Display.getCurrent() == display) {
            work.run();
        } else {
            display.syncExec(work);
        }
    }

    private static void breached(IllegalStateException breach) {
        WorkspaceProjections.breach(breach);
        LOG.warn("a live model was touched off the display thread", breach);
        String mode = System.getProperty("vellum.confinement", "");
        if ("report".equals(mode) || "strict".equals(mode)) {
            System.err.println("vellum-confinement-breach: " + breach.getMessage());
            breach.printStackTrace();
        }
        if ("strict".equals(mode)) {
            throw breach;
        }
    }

    private List<EPackage> metamodelsOf(Project base) {
        Set<EPackage> metamodels = new LinkedHashSet<>();
        for (ModelElementId id : base.elementIds()) {
            ModelElement element = base.elementForReading(id);
            if ("Model".equals(element.type())
                    && element.getAttribute(Structure.METAMODEL_NS_URI) instanceof String nsUri) {
                registry.resolve(nsUri).ifPresent(metamodels::add);
            }
        }
        if (metamodels.isEmpty()) {
            return List.of(); // no model of a registered metamodel: nothing a live resource could hold
        }
        for (String nsUri : registry.registeredNsUris()) {
            registry.resolve(nsUri).ifPresent(metamodels::add);
        }
        return new ArrayList<>(metamodels);
    }
}
