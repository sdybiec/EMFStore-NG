package com.vellum.workbench.emf;


import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.ModelExtent;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack;
import com.humanfactor.emf.repository.clientkit.emf.ShowMore;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.clientkit.emf.VellumReflectiveItemProviderAdapterFactory;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import com.vellum.workbench.ui.providers.WorkspaceViewEditor;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.notify.AdapterFactory;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.IDisposable;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.edit.provider.resource.ResourceItemProviderAdapterFactory;
import org.eclipse.emf.edit.ui.provider.AdapterFactoryContentProvider;
import org.eclipse.emf.edit.ui.provider.UnwrappingSelectionProvider;
import org.eclipse.jface.action.IMenuListener;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorSite;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.part.EditorPart;
import org.eclipse.ui.views.properties.IPropertySheetPage;
import org.eclipse.ui.views.properties.PropertySheetPage;

/**
 * The reflective model editor (M2; drill-down {@code vellum-rcp-emf-onboarding.md} §5). Materializes the versioned
 * {@code Project} of a checked-out model back into an EMF {@link XMIResource} ({@link EmfModelMapper}) against its
 * metamodel, and edits it reflectively — an EMF.Edit {@link ReflectiveItemProviderAdapterFactory} drives the tree and
 * the Properties view with no generated code. A {@link CommandStackChangeRecorder} installed on the resource turns
 * every EMF edit into a recorded operation on the {@link ProjectSpace}, so edits flow into the same pending change set
 * the M5 Commit dialog sends. Because those edits auto-persist as they are made (and are mirrored to the workspace's
 * durable pending log), the editor is never "dirty" ({@link #isDirty()} is always {@code false}) — there is no
 * unsaved buffer, so no "Save changes?" prompt on close. Commit is the versioned step; Revert discards.
 *
 * <p><b>Read-only historical mode</b> (drill-down {@code vellum-rcp-history-browser.md} §9): when the input carries a
 * {@link ReflectiveModelEditorInput#version() version}, the editor materializes the {@code Project} the server returns
 * from {@code checkoutVersion} — a point-in-time snapshot — and opens it read-only: no editing domain, no change
 * recorder, never dirty. It is a viewer over history; nothing it shows flows back to the workspace or the server.
 *
 * <p><b>Live refresh</b> (realtime auto-update): a live editor implements {@link WorkspaceViewEditor} so the
 * {@code AutoUpdateService} can re-materialize it after a remote commit advances its {@code ProjectSpace} — the
 * editor and the auto-updater share the same cached space, so {@link #reload()} rebuilds the EMF resource from the
 * merged state. Read-only historical editors do not track the workspace and ignore the call.
 *
 * <p><b>On a live space it edits the model itself</b> (the shared-model work's slice 3; {@code StructuredSpaces}). The
 * resource is the space's own, so there is no copy to build or rebuild: an applied update changes the objects the
 * tree shows, the tree hears it, and the objects and selection survive. The recorder writes through, and drops what
 * the space applies itself ({@code ProjectSpace#isInModelWork}), so an update is not recorded as an edit. Its editing
 * domain, command stack and recorder are shared with any other editor of that model ({@link LiveModels}), and closing
 * the editor never unloads the model, which belongs to the space.
 */
public final class ReflectiveModelEditor extends EditorPart
        implements WorkspaceViewEditor, IEditingDomainProvider, IMenuListener,
        org.eclipse.emf.common.ui.viewer.IViewerProvider {

    // Above this many elements, opening the editor reveals only the roots (collapsed) instead of expanding to show
    // every child, so a large model does not render tens of thousands of tree rows at open. Small models still
    // expand for convenience; a large branch renders lazily when the user chooses to expand it.
    private static final int AUTO_EXPAND_MAX_ELEMENTS = 2_000;

    private AdapterFactory adapterFactory;
    private AdapterFactoryEditingDomain editingDomain; // null in read-only historical mode
    private XMIResource resource;
    private TreeViewer viewer;
    private boolean readOnly;
    private EPackage metamodel;                 // resolved once in init(); reused by reload()
    private ProjectSpace space;                 // the live checked-out space (null in read-only mode)
    private CommandStackChangeRecorder recorder; // installed on the current resource (null in read-only mode)
    private boolean live;                       // editing the space's live model itself, not a copy (slice 3)

    @Override
    public void init(IEditorSite site, IEditorInput input) throws PartInitException {
        if (!(input instanceof ReflectiveModelEditorInput modelInput)) {
            throw new PartInitException("Unsupported editor input: " + input);
        }
        setSite(site);
        setInput(input);
        setPartName(modelInput.getName());
        readOnly = modelInput.isReadOnly();

        metamodel = new RegistryMetamodelResolver().resolve(modelInput.metamodelNsUri())
                .orElseThrow(() -> new PartInitException(
                        "Metamodel is not registered: " + modelInput.metamodelNsUri()));

        if (readOnly) {
            initHistorical(modelInput);
        } else {
            initLive(modelInput);
        }
    }

    /** The live workspace checkout: adopt a resource pre-built off the UI thread, or materialize one here. */
    private void initLive(ReflectiveModelEditorInput modelInput) throws PartInitException {
        try {
            PreparedLiveModel prepared = modelInput.prepared();
            if (prepared != null && prepared.projectId().equals(modelInput.projectId())) {
                // Open Model materialized this off the UI thread under a progress dialog — adopt it, no rebuild here.
                space = prepared.space();
                wireLiveResource(prepared.resource());
                return;
            }
            // Fallback (reload, or an open that did not pre-materialize): build on the current thread.
            ProjectSpaceView project = liveProjectSpaceView(modelInput.projectId());
            if (project == null) {
                throw new PartInitException("Project is not checked out: " + modelInput.projectId());
            }
            space = project.open();
            buildLiveResource(modelInput.getName());
        } catch (PartInitException alreadyReported) {
            throw alreadyReported;
        } catch (RuntimeException failed) {
            throw new PartInitException("Could not open " + modelInput.getName(), failed);
        }
    }

    /** The checked-out node for {@code projectId} in the current workspace, or {@code null} if it is not checked out. */
    static ProjectSpaceView liveProjectSpaceView(String projectId) {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        return workspace == null ? null : workspace.projects().stream()
                .filter(candidate -> candidate.projectId().equals(projectId))
                .findFirst().orElse(null);
    }

    /**
     * Materialize the live checkout of {@code projectId} into an editable resource — the expensive part of Open Model
     * (read the project's snapshot, build the EMF graph). Deliberately free of SWT so it can run <b>off the UI
     * thread</b>: the Open Model handler runs it under a progress dialog and hands the result to the editor via
     * {@link ReflectiveModelEditorInput}, so a large model shows progress instead of freezing the UI in {@code init}.
     */
    static PreparedLiveModel materialize(String projectId, String resourceName, EPackage metamodel) {
        ProjectSpaceView project = liveProjectSpaceView(projectId);
        if (project == null) {
            throw new IllegalStateException("Project is not checked out: " + projectId);
        }
        ProjectSpace space = project.open();
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(metamodel);
        // A live space's own resource when it has one (slice 3), else a copy. Either reads the model, so on its thread
        // (ProjectSpace#useModelThread): inline for a neutral space, the display thread for a live one. Opening the
        // space above stays off it.
        XMIResource resource = space.onModelThread(() -> {
            XMIResource liveModel = liveResourceOf(space, metamodel);
            return liveModel != null ? liveModel : mapper.toResource(
                    EmfModelMapper.domainOnly(space.project()), metamodel, resourceSet, URI.createURI(resourceName));
        });
        return new PreparedLiveModel(projectId, space, resource);
    }

    /**
     * The space's own live resource for {@code metamodel}, or null when the space is neutral (live spaces are off) or
     * holds nothing of that metamodel yet. The editor then edits it directly: no copy, no reload after an update, and
     * an update shows in the open tree because it changes the very objects the tree shows. Call on the model's thread.
     */
    private static XMIResource liveResourceOf(ProjectSpace space, EPackage metamodel) {
        return space.project() instanceof StructuredEmfProject structured
                ? structured.resourceFor(metamodel.getNsURI()) : null;
    }

    /**
     * (Re)materialize the live {@link #space} into an editable resource on the current thread, then wire it up. Reused
     * by {@link #reload()} after a realtime auto-update advances the space, and by the {@link #initLive} fallback.
     */
    private void buildLiveResource(String resourceName) {
        XMIResource liveModel = liveResourceOf(space, metamodel);
        if (liveModel != null) {
            wireLiveResource(liveModel);
            return;
        }
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(metamodel);
        wireLiveResource(mapper.toResource(
                EmfModelMapper.domainOnly(space.project()), metamodel, resourceSet, URI.createURI(resourceName)));
    }

    /**
     * Wire an already-built resource into the editor: a fresh reflective adapter factory, editing domain, command
     * stack, and a {@link CommandStackChangeRecorder} installed so EMF edits become recorded operations on the space,
     * scoped to the command that made them.
     *
     * <h2>Why the recorder is command-scoped, which it was not</h2>
     * This editor edits through {@link AdapterFactoryEditingDomain} commands — that is what makes the workbench's
     * retargeted Undo/Redo work at all — and yet recorded through a plain {@link NotificationChangeRecorder}, which
     * groups nothing. One user command therefore arrived in the pending log as a scatter of individual operations,
     * so conflict detection and merging saw N unrelated edits where the user made one, and an undo had no recorded
     * unit corresponding to the command it was undoing.
     *
     * <p>{@code CommandStackChangeRecorder} calls itself "the notification recorder's intended production wiring".
     * The production editor was the one place not using it — the same shape of gap as the suspend it could not
     * offer: a class documented as the right answer, wired nowhere that mattered.
     *
     * <p>The command stack is built before the recorder because the recorder listens to it; the editor still keeps
     * no save state of its own, since edits are recorded on the {@link ProjectSpace} rather than held for a save.
     */
    private void wireLiveResource(XMIResource built) {
        resource = built;
        live = LiveModels.isLive(space, built);
        if (live) {
            // The space's own model: its editing domain, command stack and recorder are shared by every editor showing
            // it, and outlive this one (LiveModels). The recorder writes through, recording without applying again.
            LiveModels.Shared shared = LiveModels.acquire(built, space, newAdapterFactory());
            adapterFactory = shared.adapterFactory;
            editingDomain = shared.editingDomain;
            recorder = shared.recorder;
            return;
        }
        adapterFactory = newAdapterFactory();
        // VellumCommandStack rather than BasicCommandStack: a plain stack notifies listeners at the end of
        // EVERY execute, nested ones included, so a command that runs another command through the stack announces a
        // boundary in the middle of the user's action. The recorder then files the outer command's first edits under
        // the inner command and orphans the rest. A listener cannot tell that case from two ordinary commands — only
        // the stack knows an outer execute is still running — so the fix has to be here, where the domain is built.
        VellumCommandStack commands = new VellumCommandStack();
        editingDomain = new AdapterFactoryEditingDomain(adapterFactory, commands, resource.getResourceSet());
        recorder = RecorderSettings.configured(
                new CommandStackChangeRecorder(resource, commands)); // a copy of the space: the recorder applies to it too
        recorder.install(space); // EMF edits → recorded operations on the space, one composite per command
    }

    /**
     * Fetch and materialize the {@code checkoutVersion} snapshot of one historical version — the expensive part of
     * Open Version, and the only part of it that touches the network. Free of SWT, like {@link #materialize}, so the
     * handler can run it <b>off the UI thread</b> under a progress dialog and hand the result to the editor through
     * {@link ReflectiveModelEditorInput}.
     *
     * <p>This method is the fix for {@code ReflectiveModelEditor#init}'s entry on
     * {@code display-thread-transport-calls.txt}: the round trip used to happen inside {@code initHistorical}, so
     * the workbench froze for the length of a server materialization while an editor was opening on top of it.
     */
    static PreparedHistoricalModel materializeHistorical(String projectId, VersionId version, String resourceName,
            EPackage metamodel) {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            // Mirrors materialize's missing-precondition throw. The handler reports it; init never sees it, because
            // init no longer reaches this code.
            throw new IllegalStateException("Connect to a server to open a historical version.");
        }
        CheckoutResult snapshot = session.client().checkoutVersion(projectId, version);
        Project historical = EmfModelMapper.domainOnly(snapshot.project());
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(metamodel);
        XMIResource built =
                mapper.toResource(historical, metamodel, resourceSet, URI.createURI(resourceName));
        return new PreparedHistoricalModel(projectId, version, built);
    }

    /**
     * Read-only historical version (History Browser §9): adopt the snapshot the handler already materialized and
     * present it with no editing domain and no change recorder, so nothing it shows can flow back.
     *
     * <h2>Why this REQUIRES the handoff where the live path treats it as an optimization</h2>
     * {@link #initLive} falls back to building on the current thread when no {@link PreparedLiveModel} arrives, and
     * that is safe: its fallback opens an already-checked-out project space, which is local. The historical
     * fallback was a {@code checkoutVersion} <b>round trip</b>, and keeping one here would keep the inventory entry
     * — a fallback that reaches the wire on the display thread is the entry, whether or not anything takes it.
     *
     * <p>So there is no fallback. {@code OpenVersionHandler} is the only caller that builds an input with a version
     * (the four-argument constructor is otherwise an identity for {@code findEditor}), the input is non-persistable
     * so no restore path reaches here, and a read-only editor ignores {@link #reload()}. The refusal below names
     * what to do rather than failing obscurely, for the next caller that adds a second way in.
     */
    private void initHistorical(ReflectiveModelEditorInput modelInput) throws PartInitException {
        PreparedHistoricalModel prepared = modelInput.preparedHistorical();
        if (prepared == null
                || !prepared.projectId().equals(modelInput.projectId())
                || !prepared.version().equals(modelInput.version())) {
            throw new PartInitException("A historical version must be materialized before its editor opens: "
                    + modelInput.projectId() + " @ " + modelInput.version().value()
                    + ". Fetch it with ReflectiveModelEditor.materializeHistorical off the display thread, as "
                    + "OpenVersionHandler does, and pass the result on the editor input.");
        }
        resource = prepared.resource();
        adapterFactory = newAdapterFactory();
        // No editing domain, no change recorder: a read-only snapshot of history.
    }

    /**
     * The adapter factory driving the tree and Properties view. The viewer's input is the {@link XMIResource}, so the
     * factory must be able to adapt a {@code Resource} (whose children are its root {@code EObject}s) and not only the
     * domain {@code EObject}s themselves — a bare {@link ReflectiveItemProviderAdapterFactory} would reflectively adapt
     * the {@code Resource} as if it were an {@code EObject} and throw a {@code ClassCastException}. A
     * {@link ComposedAdapterFactory} routes {@code Resource}/{@code ResourceSet} to the
     * {@link ResourceItemProviderAdapterFactory} and every domain element to the best available item provider.
     *
     * <p>The factory is backed by the global {@link ComposedAdapterFactory.Descriptor.Registry registry} that
     * generated {@code .edit} bundles populate (via the {@code org.eclipse.emf.edit.itemProviderAdapterFactories}
     * extension, keyed by metamodel nsURI). So when a metamodel ships generated Edit code — as the Extended Library
     * sample does — its generated ItemProviders drive the tree, Properties view, labels/icons and New Child/Sibling
     * menus; a metamodel without generated code falls through to the {@link ReflectiveItemProviderAdapterFactory}.
     * This picks up generated providers with no compile-time dependency on any specific metamodel, and it does not
     * change how edits are recorded — the {@link CommandStackChangeRecorder} still turns every edit into a
     * {@code ProjectSpace} operation regardless of which item provider produced the change.
     *
     * <p>Registration order is deliberate but not a priority list. {@code ComposedAdapterFactory.getFactoryForTypes}
     * treats the reflective factory as a <em>catch-all</em> (it adapts any {@code EObject}, so the {@code ANY_EOBJECT}
     * guard keeps it only as a fallback {@code result} rather than returning it) and then lets the registry's
     * metamodel-specific factory <em>override</em> that fallback. So the generated provider wins even though the
     * reflective factory is added first; the composed factory also caches the registry-created factory and wires its
     * parent, so a domain object's nested adaptations still route back through this factory (reflective/resource
     * included) for anything the generated code does not cover.
     */
    public static ComposedAdapterFactory newAdapterFactory() { // public for the friend test bundle; see the manifest
        ComposedAdapterFactory composed =
                new ComposedAdapterFactory(ComposedAdapterFactory.Descriptor.Registry.INSTANCE);
        composed.addAdapterFactory(new ResourceItemProviderAdapterFactory());
        // EMF's reflective providers, with removal of a feature-map row that works on a dynamic model; see the class.
        composed.addAdapterFactory(new VellumReflectiveItemProviderAdapterFactory());
        return composed;
    }

    @Override
    public String editingProjectId() {
        return getEditorInput() instanceof ReflectiveModelEditorInput input ? input.projectId() : null;
    }

    @Override
    public void reloadIfShowing(String projectId) {
        if (!readOnly
                && getEditorInput() instanceof ReflectiveModelEditorInput input
                && input.projectId().equals(projectId)) {
            reload();
        }
    }

    /**
     * Re-materialize the live editor from the current (auto-updated) project space: tear down the old adapter factory
     * and recorder, rebuild the resource, and re-point the tree. Runs on the UI thread.
     *
     * <p>Skipped when the editor has <em>uncommitted local edits</em>: an auto-update keeps the pending operations
     * (only the base advances and the incoming changes land in the space), so rebuilding from the space would show
     * the incoming state but drop the in-progress edits from the tree. Leaving the working copy untouched is the safe
     * choice — the incoming changes are already in the space and surface on the next manual commit/update. A passive
     * viewer with no pending edits refreshes to the merged state.
     */
    private void reload() {
        if (live) {
            return; // the update changed the objects this tree shows, and the tree heard it: nothing to rebuild
        }
        if (readOnly || viewer == null || viewer.getControl().isDisposed() || space.hasPendingOperations()) {
            return;
        }
        AdapterFactory previous = adapterFactory;
        if (recorder != null) {
            recorder.uninstall();
        }
        buildLiveResource(((ReflectiveModelEditorInput) getEditorInput()).getName());
        viewer.setContentProvider(new LazyEmfTreeContentProvider());
        viewer.setLabelProvider(new ReflectiveNodeLabelProvider());
        viewer.setInput(resource);
        revealInitialContent();
        if (previous instanceof IDisposable disposable) {
            disposable.dispose();
        }
    }

    @Override
    public void createPartControl(Composite parent) {
        // SWT.VIRTUAL + a lazy content provider so a huge branch renders only the rows on screen, not a widget per
        // descendant. Labels come from the lightweight ReflectiveNodeLabelProvider — no per-row item-provider work.
        viewer = new TreeViewer(parent, SWT.MULTI | SWT.H_SCROLL | SWT.V_SCROLL | SWT.VIRTUAL);
        viewer.setContentProvider(new LazyEmfTreeContentProvider());
        viewer.setLabelProvider(new ReflectiveNodeLabelProvider());
        viewer.setUseHashlookup(true);
        viewer.setInput(resource);
        // The tree mirrors the model's containment exactly — a container's children are its real children, at their
        // natural indices. A container with tens of thousands of children reveals them a window at a time behind a
        // single flat "N more…" leaf sibling; double-clicking it widens that container's window in place (no nesting),
        // so the structure never changes and only the on-screen rows ever materialize.
        viewer.addDoubleClickListener(event -> {
            if (event.getSelection() instanceof IStructuredSelection selection
                    && selection.getFirstElement() instanceof ShowMore more
                    && viewer.getContentProvider() instanceof LazyEmfTreeContentProvider lazy) {
                lazy.revealMore(more);
            }
        });
        revealInitialContent();
        getSite().setSelectionProvider(viewer);
        if (editingDomain != null) {
            createContextMenu(); // editable: offer New Child / New Sibling / Delete etc. on the tree
        }
    }

    /**
     * Expand the tree to show contents for a small model, but only reveal the roots (collapsed) for a large one, so
     * opening the editor does not render every descendant of a huge container up front. The size check is bounded —
     * it stops counting once the threshold is passed — so it stays cheap even for a very large model.
     */
    private void revealInitialContent() {
        viewer.expandToLevel(ModelExtent.exceeds(resource, AUTO_EXPAND_MAX_ELEMENTS) ? 1 : 2);
    }

    /**
     * The editing domain the workbench edit actions (Undo/Redo/Cut/Copy/Paste/Delete) and the New Child / New Sibling
     * menus target — supplied to {@link ReflectiveModelEditorActionBarContributor} through {@link IEditingDomainProvider}.
     * {@code null} for a read-only historical snapshot, which has nothing to edit.
     */
    @Override
    public EditingDomain getEditingDomain() {
        return editingDomain;
    }

    /**
     * A dynamic tree context menu populated on each show: the action-bar contributor adds the New Child / New Sibling
     * submenus for the current selection plus the standard edit actions. {@code UnwrappingSelectionProvider} hands the
     * actions the underlying {@code EObject}s rather than any item-provider wrappers.
     */
    private void createContextMenu() {
        MenuManager contextMenu = new MenuManager("#PopUp");
        contextMenu.add(new Separator("edit"));
        contextMenu.add(new Separator("additions"));
        contextMenu.setRemoveAllWhenShown(true);
        contextMenu.addMenuListener(this);
        Menu menu = contextMenu.createContextMenu(viewer.getControl());
        viewer.getControl().setMenu(menu);
        getSite().registerContextMenu(contextMenu, new UnwrappingSelectionProvider(viewer));
    }

    @Override
    public void menuAboutToShow(IMenuManager menuManager) {
        if (getEditorSite().getActionBarContributor() instanceof IMenuListener contributor) {
            contributor.menuAboutToShow(menuManager); // the contributor adds New Child/Sibling + edit actions
        }
    }

    /** The model tree, as every generated EMF editor offers its viewer; presence decorates it ({@code EditorTreePresence}). */
    @Override
    public org.eclipse.jface.viewers.Viewer getViewer() {
        return viewer;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getAdapter(Class<T> adapter) {
        if (adapter == IPropertySheetPage.class) {
            PropertySheetPage page = new PropertySheetPage();
            page.setPropertySourceProvider(new AdapterFactoryContentProvider(adapterFactory));
            return (T) page;
        }
        return super.getAdapter(adapter);
    }

    /**
     * Always {@code false}: this editor is never "dirty". Every edit is recorded onto the {@link ProjectSpace} as it
     * is made and mirrored to the workspace's durable pending log, so there is no unsaved editor buffer to prompt
     * about on close — the standard "Save changes?" dialog would be misleading (its "Don't Save" would not discard
     * anything). The real, versioned step is Commit (M5); discarding uncommitted work is Revert. The "you have
     * uncommitted changes" cue lives on the project in the Model Explorer, driven by the pending change set.
     */
    @Override
    public boolean isDirty() {
        return false;
    }

    @Override
    public boolean isSaveAsAllowed() {
        return false;
    }

    @Override
    public void doSave(IProgressMonitor monitor) {
        // Nothing to do: edits auto-persist to the project's pending change set (see isDirty). The editor never
        // reports dirty, so the framework never calls this on close; it is a no-op if a manual Save is invoked.
    }

    @Override
    public void doSaveAs() {
        // not supported
    }

    @Override
    public void setFocus() {
        if (viewer != null) {
            viewer.getControl().setFocus();
        }
    }

    @Override
    public void dispose() {
        if (live) {
            LiveModels.release(resource); // shared with any other editor of this model; never unloads it
        } else {
            if (recorder != null) {
                recorder.uninstall(); // detach the content adapter from the resource
            }
            if (adapterFactory instanceof IDisposable disposable) {
                disposable.dispose();
            }
        }
        super.dispose();
    }
}
