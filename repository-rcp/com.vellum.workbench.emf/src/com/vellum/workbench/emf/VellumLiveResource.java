package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.io.IOException;
import java.util.Map;
import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;

/**
 * An {@link XMIResourceImpl} whose content is a checked-out Vellum model rather than a file. It is created by
 * {@link VellumLiveResourceFactory} for {@code vellum:} URIs, so a generated EMF editor — which loads via
 * {@code resourceSet.getResource(uri, true)} — edits a live, versioned model with no change to how it loads,
 * saves, or presents anything.
 *
 * <p>One thing the editor's author does have to change, and it is deliberate: the editing domain must be built on a
 * {@link VellumCommandStack}. Loading transparently was never the hard part; recording the edits <em>as the
 * commands the user actually ran</em> is, and a stack that cannot say when a command begins or ends cannot support
 * it. An editor that has not opted in is refused rather than served a change package that is quietly wrong — see
 * {@link #bindCommandStack} and {@link UnsupportedCommandStackException}.
 *
 * <p>{@link #load} materializes the model's {@code ProjectSpace} into this resource ({@link EmfModelMapper}, each
 * element keyed by its stable id) and installs a {@link NotificationChangeRecorder}, so every edit the generated
 * editor makes becomes a recorded operation on the space — the same pending change set the M5 Commit dialog sends.
 * {@link #save} is a no-op: there is no file, and edits are already persisted to the pending log as they are made.
 *
 * <p>Closing without saving does <em>not</em> discard already-recorded edits: versioning is Commit, discarding is
 * Revert. So the editor is never shown dirty. An editor generated with the Vellum templates answers {@code isDirty}
 * itself on a {@code vellum:} input, and {@code ModelEditorOpener.keepClean} marks any other's command stack saved
 * after each change.
 *
 * <p><b>This is the copy, made only when there is no live model to lend.</b> That is when live models are off
 * ({@code -Dvellum.structuredSpaces=false}), or the space holds no loaded resource for the namespace
 * ({@link LiveModels#lend}). Then {@link #load} builds the whole model on the UI thread, in the generated editor's
 * {@code createModel}, unlike the reflective editor's off-thread prepare. With live models on, the default, the
 * editor borrows the space's own resource instead, which was built off the UI thread when the space opened.
 */
public final class VellumLiveResource extends XMIResourceImpl {

    private transient ProjectSpace space;
    private transient String projectId;
    private transient ChangeRecorder recorder;
    private transient CommandStack boundStack;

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

        projectId = id.projectId();
        space = node.open();
        if (getResourceSet() != null) {
            getResourceSet().getPackageRegistry().put(metamodel.getNsURI(), metamodel);
        }
        new EmfModelMapper().toResource(EmfModelMapper.domainOnly(space.project()), metamodel, this);
        // This resource is a COPY of space.project(); the recorder sees that and applies each edit to the space too.
        recorder = new NotificationChangeRecorder(this);
        recorder.install(this::currentSpace); // resolved on every edit — see currentSpace
    }

    /**
     * The project space to record into, resolved from the workspace by id rather than remembered.
     *
     * <h2>Why this is not simply the field</h2>
     * It was, and edits went missing. A {@code ProjectSpace} is a materialization, not an identity:
     * {@code ProjectSpaceView.open()} builds one lazily and {@code close()} drops it so the next open rebuilds,
     * and a session change rebuilds the workspace's nodes outright. An editor opened before any of that kept
     * recording into the instance it captured — which nothing else reads any more.
     *
     * <p>Measured in the RCP suite before this changed: the editor's space held the two operations a
     * {@code SetCommand} had just produced, while the workspace's held none. The edits were real, correctly
     * recorded, and invisible to the pending change package and to Commit. Silent, because the model in front of
     * the user was right and only the log was wrong.
     *
     * <p>Resolved by {@code projectId} through the current workspace, so it survives both the space being
     * re-materialized and the node being replaced. Falls back to the captured instance only if the project has
     * genuinely gone from the workspace — a removed project — where recording into the old space is no worse than
     * failing, and the editor is about to be closed anyway.
     */
    private ProjectSpace currentSpace() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        if (workspace != null && workspace.isLoaded() && projectId != null) {
            ProjectSpaceView node = workspace.project(projectId).orElse(null);
            if (node != null) {
                return node.open();
            }
        }
        return space;
    }

    /**
     * Upgrades recording from per-notification to per-command, once an editor's command stack is known.
     *
     * <h2>Why this is not done at load time</h2>
     * A resource is materialized before any editor exists, and may be opened by an editor that has no command stack
     * at all, so the recorder installed above is the one that needs nothing: every notification becomes an
     * operation. That is never wrong, and it is also never grouped — the generated editor's edits reached the
     * change package as a flat run of operations with no record of which command produced them, while
     * {@code ReflectiveModelEditor} (which builds its own domain, so it could install the command recorder up
     * front) got grouping and labels. Same product, two editors, two different change packages.
     *
     * <p>{@code ModelEditorOpener} calls this when it opens an editor that provides an editing domain, which is the
     * first moment the stack exists. Idempotent per <em>stack</em>, which is the distinction that matters: skipping
     * whenever a command recorder was already installed is right for a second call about the same editor and wrong
     * for a second editor, because each editor builds its own stack. A resource reopened in a new editor would stay
     * bound to the closed one's and record nothing.
     *
     * <h2>Why an unsupported stack is refused rather than tolerated</h2>
     * An editor builds its command stack in {@code initializeEditingDomain()} and exposes no setter, so the stack
     * cannot be replaced from here — only listened to, and listening cannot reach the three facts only the stack
     * holds. This used to bind anyway and record with those flaws; it now throws
     * {@link UnsupportedCommandStackException}, and {@link ModelEditorOpener} turns that into a refused open with
     * the remedy in the message. The reasoning is on the exception: the resulting change package is wrong rather
     * than coarse, it is the artifact that syncs, and nothing can detect when it has gone wrong.
     *
     * <p>The opt-in is the editor author's and it is small. {@code ReflectiveModelEditor} passes the stack when it
     * constructs its domain; the sample Extended Library editor generates it, from the Vellum editor templates the
     * genmodel switches on — generated code and a bundle dependency, both taken deliberately, and both demonstrated
     * so a third party can copy them (or hand-write the same as an {@code @generated NOT}). See
     * {@code GeneratedEditorCommandStackTest}.
     */
    public void bindCommandStack(String editorId, CommandStack stack) {
        if (space == null || stack == null || stack == boundStack) {
            return;
        }
        // Checked BEFORE anything is torn down. Uninstalling first and failing afterwards would leave the resource
        // with no recorder at all — an editor that records nothing, silently, which is the failure this refuses.
        if (!(stack instanceof VellumCommandStack nesting)) {
            throw new UnsupportedCommandStackException(editorId, stack);
        }
        recorder.uninstall(); // stop recording through the old one; the command recorder wraps one of its own
        recorder = RecorderSettings.configured(new CommandStackChangeRecorder(this, nesting));
        recorder.install(this::currentSpace);
        boundStack = stack;
    }
}
