package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.realtime.EditActivity;

import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.edit.provider.resource.ResourceItemProviderAdapterFactory;
import org.eclipse.emf.edit.ui.provider.AdapterFactoryContentProvider;
import org.eclipse.emf.edit.ui.provider.AdapterFactoryLabelProvider;

import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.widgets.Composite;

/**
 * SKETCH — the editor spine: the plain-SWT counterpart of the RCP {@code ReflectiveModelEditor} / {@code
 * VellumLiveResource}, built entirely on the neutral kit. This is "EmfWorkspaceProject wired to a command stack and a
 * TreeViewer".
 *
 * <p><b>The whole Vellum integration is one line:</b> {@code recorder.install(space)} — after that, every edit the user
 * makes through the EMF command stack is translated to an {@code AbstractOperation} and appended to the {@link
 * ProjectSpace}'s pending change package (the commit log), with zero further editor code. Everything else here is stock
 * EMF.Edit that a standalone SWT app would write anyway.
 *
 * <p>Implements {@link EditActivity} so the realtime admission guard (feature 5) can defer incoming updates while the
 * user is mid-edit.
 */
public final class VellumModelEditor implements EditActivity, AutoCloseable {

    private final ProjectSpaceView projectView;
    private final EPackage metamodel;

    private ProjectSpace space;
    private ResourceSet resourceSet;
    private XMIResource resource;
    private ComposedAdapterFactory adapterFactory;
    private AdapterFactoryEditingDomain editingDomain;
    private BasicCommandStack commandStack;
    private CommandStackChangeRecorder recorder;
    private TreeViewer viewer;

    private volatile long lastEditMillis = System.currentTimeMillis();

    public VellumModelEditor(ProjectSpaceView projectView, EPackage metamodel) {
        this.projectView = projectView;
        this.metamodel = metamodel;
    }

    /**
     * Build the model spine and the tree. Mirror of {@code EmfWorkspaceProject.build()} plus a JFace viewer:
     * <ol>
     *   <li>a configured {@link ResourceSet} from {@link EmfModelMapper};</li>
     *   <li>materialize the checked-out/opened {@link ProjectSpace} into an {@link XMIResource} — <b>before</b>
     *       installing the recorder, so the initial load is not recorded as edits;</li>
     *   <li>the EMF.Edit adapter-factory stack (ItemProviders) — a metamodel with a generated {@code .edit} jar
     *       (e.g. {@code vellum-sdk-emf-sample-edit}) is picked up from the global descriptor registry; otherwise the
     *       reflective factory is the fallback;</li>
     *   <li>an {@link AdapterFactoryEditingDomain} over a {@link BasicCommandStack} — plain EMF, this is your do/undo
     *       (feature 8), no RCP involved;</li>
     *   <li>{@link CommandStackChangeRecorder#install(ProjectSpace)} — one command == one {@code CompositeOperation}
     *       == one commit-log entry == one undo step.</li>
     * </ol>
     */
    public void createPartControl(Composite parent) {
        EmfModelMapper mapper = new EmfModelMapper();
        resourceSet = mapper.newResourceSet(metamodel);

        space = projectView.open(); // lazy, idempotent — from WorkspaceView / ProjectSpaceView (feature 2)
        resource = mapper.toResource(
                EmfModelMapper.domainOnly(space.project()), metamodel, resourceSet,
                URI.createURI("vellum:" + projectView.projectId())); // opaque in-memory URI; no file, no vellum: factory

        adapterFactory = new ComposedAdapterFactory(ComposedAdapterFactory.Descriptor.Registry.INSTANCE);
        adapterFactory.addAdapterFactory(new ResourceItemProviderAdapterFactory());
        adapterFactory.addAdapterFactory(new ReflectiveItemProviderAdapterFactory()); // catch-all fallback

        commandStack = new BasicCommandStack();
        editingDomain = new AdapterFactoryEditingDomain(adapterFactory, commandStack, resourceSet);

        // THE integration seam. Records per command-stack transaction; track edit time for the admission guard.
        recorder = new CommandStackChangeRecorder(resource, commandStack);
        recorder.install(space);
        commandStack.addCommandStackListener(e -> lastEditMillis = System.currentTimeMillis());

        viewer = new TreeViewer(parent);
        viewer.setContentProvider(new AdapterFactoryContentProvider(adapterFactory));
        viewer.setLabelProvider(new AdapterFactoryLabelProvider(adapterFactory));
        viewer.setInput(resource);
        // Wire viewer selection -> PresenceManager.announceHere(projectId, elementId) for per-element presence (feat 3).
    }

    public TreeViewer viewer() {
        return viewer;
    }

    public AdapterFactoryEditingDomain editingDomain() {
        return editingDomain;
    }

    public String projectId() {
        return projectView.projectId();
    }

    // --- do / undo (feature 8): stock EMF command stack, framework-neutral ------------------------------------------

    public void undo() {
        if (commandStack.canUndo()) {
            commandStack.undo(); // the undo is itself a recorded inverse composite; canonizePending() collapses pairs
            space.canonizePending();
            viewer.refresh();
        }
    }

    public void redo() {
        if (commandStack.canRedo()) {
            commandStack.redo();
            viewer.refresh();
        }
    }

    /** Discard all local edits back to the base version (there is no undo of *committed* work). */
    public void revertToBase() {
        recorder.suspend();
        try {
            space.revert();
        } finally {
            recorder.resume();
        }
        viewer.refresh();
    }

    // --- applying INCOMING changes: suspend recording so remote edits are not echoed back as local ------------------

    /**
     * Apply a server update / merge result into the open model. The recorder is suspended for the duration so the
     * incoming operations are not re-recorded as fresh local edits (feature 1 / 4). Called from the auto-update
     * reactions on the UI thread.
     */
    public void applyIncoming(Runnable mutation) {
        recorder.suspend();
        try {
            mutation.run(); // e.g. controller.update() — mutates space.project() and the shared resource
        } finally {
            recorder.resume();
        }
        viewer.refresh();
    }

    /** Re-materialize the tree from the (now-merged) space — the reload the RCP {@code reloadIfShowing} does. */
    public void reloadIfShowing(String changedProjectId) {
        if (!projectView.projectId().equals(changedProjectId)) {
            return;
        }
        if (space.hasPendingOperations()) {
            return; // don't clobber in-progress local edits (mirrors ReflectiveModelEditor)
        }
        viewer.refresh();
    }

    // --- commit / update through the neutral controller (feature 2 network verbs) ----------------------------------

    public SynchronizationController controller() {
        // A SynchronizationController(space, ...) or the EmfWorkspaceProject RecorderManagedController drives
        // commit()/update()/resolve()/sync(); wire it in VellumEditorSession where the ServerConnection lives.
        throw new UnsupportedOperationException("SKETCH: obtain the controller from VellumEditorSession");
    }

    // --- EditActivity (feature 5): what the admission guard reads ---------------------------------------------------

    @Override
    public boolean localDirty() {
        return space.hasPendingOperations();
    }

    @Override
    public boolean compositeOpen() {
        return false; // true while a multi-step compound command is mid-flight, if you expose that
    }

    @Override
    public long millisSinceLastEdit() {
        return System.currentTimeMillis() - lastEditMillis;
    }

    @Override
    public void close() {
        if (recorder != null) {
            recorder.uninstall();
        }
        if (adapterFactory != null) {
            adapterFactory.dispose();
        }
    }
}
