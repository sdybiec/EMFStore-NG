package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.samples.SampleLibrary;
import com.vellum.workbench.ui.logging.PlatformLog;
import java.util.Set;
import org.eclipse.ui.IStartup;

/**
 * Populates {@link WorkbenchMetamodels} at workbench start-up so models open without hand-registering their
 * metamodels (drill-down {@code vellum-rcp-emf-onboarding.md} §2, §6):
 *
 * <ul>
 *   <li>restores the dynamic {@code .ecore} metamodels the user registered in previous sessions (from
 *       {@link WorkbenchMetamodels#store()}), and</li>
 *   <li>registers the bundled sample metamodels, so a checked-out sample (e.g. the Gutenberg Library) is browsable
 *       and openable out of the box.</li>
 * </ul>
 *
 * <p>Runs via {@code org.eclipse.ui.startup}, i.e. on a background thread after the workbench is up: the
 * {@code .ecore} loads stay off the UI thread and {@link WorkbenchMetamodels#registry()} is thread-safe. Each step
 * is best-effort — a failure is logged and never blocks start-up; the user can still register metamodels by hand.
 */
public final class MetamodelStartup implements IStartup {

    private static final PlatformLog LOG = PlatformLog.forClass(MetamodelStartup.class); // ADR 0010: OSGi Log Service

    @Override
    public void earlyStartup() {
        MetamodelRegistry registry = WorkbenchMetamodels.registry();
        // First, so spaces opened from now on can hold live models (StructuredSpaces; off unless enabled). It reads the
        // registry as each space opens, so the metamodels restored below are seen without installing it again.
        com.vellum.workbench.ui.session.WorkspaceProjections.install(new StructuredSpaces(registry));

        try {
            // Teach EMF the vellum: scheme, so a generated EMF editor opened on a vellum: URI loads a checked-out
            // model (materialized + change-recorded) instead of a file. Global + idempotent; safe to set once here.
            org.eclipse.emf.ecore.resource.Resource.Factory.Registry.INSTANCE.getProtocolToFactoryMap()
                    .put(VellumModelUri.SCHEME, new VellumLiveResourceFactory());
        } catch (RuntimeException failed) {
            LOG.warn("Could not register the vellum: resource factory: " + failed.getMessage());
        }

        try {
            Set<String> restored = WorkbenchMetamodels.store().reload(registry);
            if (!restored.isEmpty()) {
                LOG.info("Restored " + restored.size() + " registered metamodel(s) from a previous session.");
            }
        } catch (RuntimeException failed) {
            LOG.warn("Could not restore previously registered metamodels: " + failed.getMessage());
        }

        try {
            Set<String> registered = new SampleLibrary().register(registry);
            LOG.info("Registered bundled sample metamodels: " + String.join(", ", registered));
        } catch (RuntimeException failed) {
            LOG.warn("Could not register the bundled sample metamodels: " + failed.getMessage());
        }

        try {
            // Let the change tree (Commit/Update/Compare) show each element's metamodel icon via EMF.Edit.
            com.vellum.rcp.ui.changetree.ElementTypeIcons.set(new EmfElementIcons());
        } catch (RuntimeException failed) {
            LOG.warn("Could not install element-type icons: " + failed.getMessage());
        }

        try {
            // Let the change trees name elements, features and values as the editors do, through the same item
            // providers the reflective model editor uses (generated ones first, through the registry).
            com.humanfactor.emf.repository.clientkit.sync.ElementLabellers.install(
                    new com.humanfactor.emf.repository.clientkit.emf.ItemProviderLabeller(
                            ReflectiveModelEditor.newAdapterFactory(), MetamodelStartup::registeredMetamodels));
        } catch (RuntimeException failed) {
            LOG.warn("Could not install item-provider labels for the change trees: " + failed.getMessage());
        }

        try {
            // Roll a peer on an element up to the model and folders that hold it: the metamodels say what contains what.
            com.vellum.workbench.ui.services.PresenceService.get().useContainment(() ->
                    com.humanfactor.emf.repository.clientkit.emf.EcoreContainmentPolicy.of(registeredMetamodels()));
            // And tell presence where the user is from editors too, not only from the Model Explorer. Selection
            // listeners belong to the UI thread; this start-up runs off it.
            org.eclipse.swt.widgets.Display.getDefault().asyncExec(EditorPresence::install);
            // Tell the rest of the workbench which project a generated editor shows: its vellum: URI says, and only
            // this layer can read one. Link with Editor follows generated editors through this.
            com.vellum.workbench.ui.providers.EditorProjects.addResolver(part ->
                    part instanceof org.eclipse.ui.IEditorPart editor
                            && VellumModelInputTester.isVellumModel(editor.getEditorInput())
                            ? VellumModelUri.parse(((org.eclipse.emf.common.ui.URIEditorInput) editor.getEditorInput())
                                    .getURI()).projectId()
                            : null);
        } catch (RuntimeException failed) {
            LOG.warn("Could not install presence for editors: " + failed.getMessage());
        }

        try {
            // Option B(i): let share upload, and checkout fetch-and-register, a project's .ecore metamodel through the
            // workbench registry — without the UI bundle depending on this EMF layer.
            com.humanfactor.emf.repository.clientkit.mapping.MetamodelDistribution.bind(new WorkbenchMetamodelDistribution());
        } catch (RuntimeException failed) {
            LOG.warn("Could not install metamodel distribution: " + failed.getMessage());
        }

        try {
            // ADR 0014 phase 4: bind the EMF handler for the metamodel-neutral content-type seam, so checkout resolves
            // a project by its recorded content-type (dispatching through ContentTypes) — the generalization of the
            // metamodel-id path above. Registers/persists through the same workbench registry + store.
            com.humanfactor.emf.repository.clientkit.mapping.ContentTypes.bind(
                    new com.humanfactor.emf.repository.clientkit.emf.EmfContentTypeHandler(
                            registry, WorkbenchMetamodelDistribution::persist));
        } catch (RuntimeException failed) {
            LOG.warn("Could not install the EMF content-type handler: " + failed.getMessage());
        }
    }

    /** The workbench's registered metamodels, asked afresh each time so a metamodel registered later is found. */
    private static java.util.List<org.eclipse.emf.ecore.EPackage> registeredMetamodels() {
        MetamodelRegistry registry = WorkbenchMetamodels.registry();
        java.util.List<org.eclipse.emf.ecore.EPackage> metamodels = new java.util.ArrayList<>();
        for (String nsUri : registry.registeredNsUris()) {
            registry.resolve(nsUri).ifPresent(metamodels::add);
        }
        return metamodels;
    }
}
