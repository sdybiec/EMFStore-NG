package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.model.Project;
import com.vellum.workbench.ui.RepositorySession;
import com.vellum.workbench.ui.WorkbenchSession;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.notify.AdapterFactory;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.provider.IDisposable;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.edit.ui.provider.AdapterFactoryContentProvider;
import org.eclipse.emf.edit.ui.provider.AdapterFactoryLabelProvider;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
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
 * the Properties view with no generated code. A {@link NotificationChangeRecorder} installed on the resource turns
 * every EMF edit into a recorded operation on the {@link ProjectSpace}, so edits flow into the same pending change set
 * the M5 Commit dialog sends — "Save" here only clears the editor's dirty marker; committing is the separate,
 * versioned step.
 *
 * <p><b>Read-only historical mode</b> (drill-down {@code vellum-rcp-history-browser.md} §9): when the input carries a
 * {@link ReflectiveModelEditorInput#version() version}, the editor materializes the {@code Project} the server returns
 * from {@code checkoutVersion} — a point-in-time snapshot — and opens it read-only: no editing domain, no change
 * recorder, never dirty. It is a viewer over history; nothing it shows flows back to the workspace or the server.
 */
public final class ReflectiveModelEditor extends EditorPart {

    private AdapterFactory adapterFactory;
    private BasicCommandStack commandStack; // null in read-only historical mode
    private XMIResource resource;
    private TreeViewer viewer;
    private boolean dirty;
    private boolean readOnly;

    @Override
    public void init(IEditorSite site, IEditorInput input) throws PartInitException {
        if (!(input instanceof ReflectiveModelEditorInput modelInput)) {
            throw new PartInitException("Unsupported editor input: " + input);
        }
        setSite(site);
        setInput(input);
        setPartName(modelInput.getName());
        readOnly = modelInput.isReadOnly();

        EPackage metamodel = new RegistryMetamodelResolver().resolve(modelInput.metamodelNsUri())
                .orElseThrow(() -> new PartInitException(
                        "Metamodel is not registered: " + modelInput.metamodelNsUri()));

        if (readOnly) {
            initHistorical(modelInput, metamodel);
        } else {
            initLive(modelInput, metamodel);
        }
    }

    /** The live workspace checkout: materialize the checked-out {@code ProjectSpace} and record edits onto it. */
    private void initLive(ReflectiveModelEditorInput modelInput, EPackage metamodel) throws PartInitException {
        WorkspaceModel workspace = WorkbenchSession.workspaceModel();
        ProjectNode project = workspace == null ? null : workspace.projects().stream()
                .filter(candidate -> candidate.projectId().equals(modelInput.projectId()))
                .findFirst().orElse(null);
        if (project == null) {
            throw new PartInitException("Project is not checked out: " + modelInput.projectId());
        }
        try {
            ProjectSpace space = project.open();
            EmfModelMapper mapper = new EmfModelMapper();
            ResourceSet resourceSet = mapper.newResourceSet(metamodel);
            resource = mapper.toResource(space.project(), metamodel, resourceSet,
                    URI.createURI(modelInput.getName()));
            adapterFactory = new ReflectiveItemProviderAdapterFactory();
            commandStack = new BasicCommandStack();
            // The editing domain registers itself as an adapter on the resource set, so the reflective
            // item providers reach it through the model; it needs no field of its own here.
            new AdapterFactoryEditingDomain(adapterFactory, commandStack, resourceSet);
            commandStack.addCommandStackListener(event -> refreshDirty());
            new NotificationChangeRecorder(resource).install(space); // EMF edits → recorded operations on the space
        } catch (RuntimeException failed) {
            throw new PartInitException("Could not open " + modelInput.getName(), failed);
        }
    }

    /**
     * Read-only historical version (History Browser §9): materialize the {@code checkoutVersion} snapshot the server
     * returns and present it with no editing domain and no change recorder, so nothing it shows can flow back.
     */
    private void initHistorical(ReflectiveModelEditorInput modelInput, EPackage metamodel) throws PartInitException {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            throw new PartInitException("Connect to a server to open a historical version.");
        }
        try {
            CheckoutResult snapshot = session.client().checkoutVersion(modelInput.projectId(), modelInput.version());
            Project historical = snapshot.project();
            EmfModelMapper mapper = new EmfModelMapper();
            ResourceSet resourceSet = mapper.newResourceSet(metamodel);
            resource = mapper.toResource(historical, metamodel, resourceSet, URI.createURI(modelInput.getName()));
            adapterFactory = new ReflectiveItemProviderAdapterFactory();
            // No editing domain, no change recorder: a read-only snapshot of history.
        } catch (RuntimeException failed) {
            throw new PartInitException("Could not open " + modelInput.getName(), failed);
        }
    }

    @Override
    public void createPartControl(Composite parent) {
        viewer = new TreeViewer(parent, SWT.MULTI | SWT.H_SCROLL | SWT.V_SCROLL);
        viewer.setContentProvider(new AdapterFactoryContentProvider(adapterFactory));
        viewer.setLabelProvider(new AdapterFactoryLabelProvider(adapterFactory));
        viewer.setUseHashlookup(true);
        viewer.setInput(resource);
        viewer.expandToLevel(2);
        getSite().setSelectionProvider(viewer);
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

    private void refreshDirty() {
        boolean nowDirty = commandStack.isSaveNeeded();
        if (nowDirty != dirty) {
            dirty = nowDirty;
            if (viewer != null && !viewer.getControl().isDisposed()) {
                viewer.getControl().getDisplay().asyncExec(() -> firePropertyChange(PROP_DIRTY));
            }
        }
    }

    @Override
    public boolean isDirty() {
        return dirty;
    }

    @Override
    public boolean isSaveAsAllowed() {
        return false;
    }

    @Override
    public void doSave(IProgressMonitor monitor) {
        if (readOnly || commandStack == null) {
            return; // a historical snapshot has nothing to save
        }
        // The edits are already recorded on the ProjectSpace; Save only clears the editor's dirty marker. The
        // durable, versioned step is Commit (M5), which sends the recorded operations.
        commandStack.saveIsDone();
        dirty = false;
        firePropertyChange(PROP_DIRTY);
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
        if (adapterFactory instanceof IDisposable disposable) {
            disposable.dispose();
        }
        super.dispose();
    }
}
