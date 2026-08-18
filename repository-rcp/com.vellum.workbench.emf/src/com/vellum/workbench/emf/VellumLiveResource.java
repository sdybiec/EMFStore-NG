package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.io.IOException;
import java.util.Map;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;

/**
 * An {@link XMIResourceImpl} whose content is a checked-out Vellum model rather than a file. It is created by
 * {@link VellumLiveResourceFactory} for {@code vellum:} URIs, so an <em>unmodified</em> generated EMF editor —
 * which loads via {@code resourceSet.getResource(uri, true)} — transparently edits a live, versioned model.
 *
 * <p>{@link #load} materializes the model's {@code ProjectSpace} into this resource ({@link EmfModelMapper}, each
 * element keyed by its stable id) and installs a {@link NotificationChangeRecorder}, so every edit the generated
 * editor makes becomes a recorded operation on the space — the same pending change set the M5 Commit dialog sends.
 * {@link #save} is a no-op: there is no file, and edits are already persisted to the pending log as they are made.
 *
 * <p>Note the generated editor still tracks a command-stack "dirty" state of its own, so it may prompt to save on
 * close; saving is harmless (a no-op) and closing without saving does <em>not</em> discard already-recorded edits —
 * versioning is Commit, discarding is Revert. Large models materialize on the UI thread here (unlike the reflective
 * editor's off-thread prepare); the sample is small, and heavier models are opened in the reflective editor.
 */
public final class VellumLiveResource extends XMIResourceImpl {

    private transient ProjectSpace space;
    private transient NotificationChangeRecorder recorder;

    public VellumLiveResource(URI uri) {
        super(uri);
    }

    /** The live space this resource is bound to, available once {@link #load} has run. */
    public ProjectSpace space() {
        return space;
    }

    @Override
    public void load(Map<?, ?> options) throws IOException {
        if (isLoaded()) {
            return;
        }
        try {
            materializeLive();
        } catch (RuntimeException failed) {
            throw new IOException("Could not open the checked-out model: " + failed.getMessage(), failed);
        }
        setLoaded(true);
        setModified(false);
    }

    @Override
    public void save(Map<?, ?> options) {
        // Edits are recorded to the ProjectSpace as they happen; there is no file to write. A no-op save lets the
        // generated editor's Save action succeed and clear its dirty marker.
        setModified(false);
    }

    private void materializeLive() {
        VellumModelUri id = VellumModelUri.parse(getURI());
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        if (workspace == null || !workspace.isLoaded()) {
            throw new IllegalStateException("the workspace is not ready");
        }
        ProjectSpaceView node = workspace.project(id.projectId())
                .orElseThrow(() -> new IllegalStateException("project is not checked out: " + id.projectId()));
        EPackage metamodel = WorkbenchMetamodels.registry().resolve(id.nsUri())
                .orElseGet(() -> EPackage.Registry.INSTANCE.getEPackage(id.nsUri()));
        if (metamodel == null) {
            throw new IllegalStateException("metamodel is not registered: " + id.nsUri());
        }

        space = node.open();
        if (getResourceSet() != null) {
            getResourceSet().getPackageRegistry().put(metamodel.getNsURI(), metamodel);
        }
        new EmfModelMapper().toResource(EmfModelMapper.domainOnly(space.project()), metamodel, this);
        recorder = new NotificationChangeRecorder(this);
        recorder.install(space); // EMF edits in the generated editor → recorded operations on the space
    }
}
