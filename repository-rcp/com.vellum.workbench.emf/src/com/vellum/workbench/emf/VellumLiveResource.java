package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.NestingAwareCommandStack;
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

        space = node.open();
        if (getResourceSet() != null) {
            getResourceSet().getPackageRegistry().put(metamodel.getNsURI(), metamodel);
        }
        new EmfModelMapper().toResource(EmfModelMapper.domainOnly(space.project()), metamodel, this);
        recorder = new NotificationChangeRecorder(this);
        recorder.install(space); // EMF edits in the generated editor → recorded operations on the space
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
     * <h2>What this cannot reach, and it is worth being exact</h2>
     * The generated editor constructs its own {@code BasicCommandStack} in {@code initializeEditingDomain()}, and
     * there is no setter, so the stack cannot be replaced from here — only listened to. That is enough for grouping
     * and for command labels, and not enough for the two things only a {@link NestingAwareCommandStack} can
     * provide: a nested {@code execute} still announces a boundary of its own, and an edit made outside any command
     * is still absorbed by the next one. On this path that absorption is rare (the generated editor edits
     * exclusively through commands, and an incoming update suspends the recorder), but it is a real difference from
     * the reflective editor, not a theoretical one.
     *
     * <p>Closing it properly means the generated editor constructing our stack — an {@code @generated NOT} on
     * {@code initializeEditingDomain}, which EMF's generator preserves across regeneration. That is a change to a
     * sample bundle's generated code and a dependency it does not currently have, so it is named here rather than
     * taken quietly.
     */
    public void bindCommandStack(CommandStack stack) {
        if (space == null || stack == null || stack == boundStack) {
            return;
        }
        recorder.uninstall(); // stop recording through the old one; the command recorder wraps one of its own
        recorder = new CommandStackChangeRecorder(this, stack);
        recorder.install(space);
        boundStack = stack;
    }
}
