package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.realtime.EditActivity;

import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.edit.provider.resource.ResourceItemProviderAdapterFactory;

/**
 * The Vellum-aware EMF editing spine — <b>headless and SWT-free</b>. This is the deep integration itself: an EMF
 * {@link AdapterFactoryEditingDomain} over a {@link BasicCommandStack}, with a {@link CommandStackChangeRecorder}
 * installed on a Vellum {@link ProjectSpace}. After construction, every edit the user makes through the command stack
 * is translated to an invertible operation and appended to the project's pending change package — no other code
 * touches Vellum.
 *
 * <p>It carries no SWT: a {@link org.eclipse.jface.viewers.TreeViewer} and its {@code AdapterFactory*Provider}s (see
 * the {@code swt} source set) attach on top of {@link #adapterFactory()} and {@link #editingDomain()}. The RCP
 * {@code VellumLiveResource} / {@code ReflectiveModelEditor} do exactly this wiring inside the workbench; this class is
 * that wiring with the workbench removed, which is why it is unit-testable with no display.
 *
 * <p>Implements {@link EditActivity} so the realtime admission guard can defer an incoming update while the user is
 * mid-edit.
 */
public final class VellumEmfEditingSession implements EditActivity, AutoCloseable {

    private final ProjectSpace space;
    private final XMIResource resource;
    private final ComposedAdapterFactory adapterFactory;
    private final AdapterFactoryEditingDomain editingDomain;
    private final VellumCommandStack commandStack;
    private final CommandStackChangeRecorder recorder;

    private volatile long lastEditMillis = System.currentTimeMillis();

    /**
     * Wire an editing domain + command stack + change recorder over an already-materialized {@code resource} and the
     * {@code space} it should record into. The resource's contents must already be populated (do not record the
     * initial load as edits).
     */
    public VellumEmfEditingSession(ProjectSpace space, XMIResource resource) {
        this(space, resource, false);
    }

    /**
     * @param resourceIsACopy {@code true} when {@code resource} was materialized from {@code space}'s project rather
     *                        than being that project's own write-through resource. Then each recorded edit must also
     *                        be applied to the space's project, or the space is left at its old content while its
     *                        pending list carries the edit, and a commit labels the old content with the new version.
     *                        That is the defect fixed in the workbench as {@code appliesToTheSpace()}; {@link #open}
     *                        is the copy case and had it too.
     */
    private VellumEmfEditingSession(ProjectSpace space, XMIResource resource, boolean resourceIsACopy) {
        this.space = space;
        this.resource = resource;

        this.adapterFactory = new ComposedAdapterFactory(ComposedAdapterFactory.Descriptor.Registry.INSTANCE);
        adapterFactory.addAdapterFactory(new ResourceItemProviderAdapterFactory());
        adapterFactory.addAdapterFactory(new ReflectiveItemProviderAdapterFactory()); // generated .edit jar wins via registry

        this.commandStack = new VellumCommandStack();
        this.editingDomain = new AdapterFactoryEditingDomain(adapterFactory, commandStack, resource.getResourceSet());

        // THE integration seam. One command == one composite operation == one commit-log entry == one undo step.
        CommandStackChangeRecorder recording = new CommandStackChangeRecorder(resource, commandStack);
        this.recorder = resourceIsACopy ? recording.appliesToTheSpace() : recording;
        recorder.install(space);
        commandStack.addCommandStackListener(e -> lastEditMillis = System.currentTimeMillis());
    }

    /**
     * Convenience for the real flow: open the project, map its model into a fresh in-memory resource, and wire the
     * spine — the plain-Maven equivalent of what {@code VellumLiveResource.materializeLive()} does under RCP.
     */
    public static VellumEmfEditingSession open(ProjectSpaceView view, EPackage metamodel) {
        ProjectSpace space = view.open(); // lazy, idempotent
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet(metamodel);
        XMIResource resource = mapper.toResource(
                EmfModelMapper.domainOnly(space.project()), metamodel, rs,
                URI.createURI("vellum:" + view.projectId()));
        return new VellumEmfEditingSession(space, resource, true); // a copy of the space's project, so apply

    }

    // --- what the SWT view and the sync layer read ------------------------------------------------------------------

    public ComposedAdapterFactory adapterFactory() {
        return adapterFactory;
    }

    public AdapterFactoryEditingDomain editingDomain() {
        return editingDomain;
    }

    public CommandStack commandStack() {
        return commandStack;
    }

    public XMIResource resource() {
        return resource;
    }

    public ProjectSpace space() {
        return space;
    }

    // --- do / undo (feature 8): stock EMF command stack, framework-neutral ------------------------------------------

    /**
     * Undo the last command — the recorder removes what it recorded, so nothing needs collapsing afterwards.
     *
     * <p>This used to read {@code commandStack.undo(); space.canonizePending();}, because an undo appended the
     * inverse operations and the pair had to be annihilated to leave the log clean. Two costs came with that. The
     * annihilation relied on {@code reverse()} equality holding for every operation shape, which is exactly the
     * assumption that fails for a rebased index-bearing operation; and {@code canonizePending} rewrites the
     * <em>durable</em> log in place, truncate-then-refill, which {@code doCommit} deliberately refuses to do for
     * crash safety — an eager rewrite here opened the window that one avoids.
     *
     * <p>{@code CommandStackChangeRecorder} now pops the command's entry instead, so the log is already clean and
     * the durable log is only appended to and cleared, never rewritten mid-edit.
     */
    public void undo() {
        if (commandStack.canUndo()) {
            commandStack.undo();
        }
    }

    public void redo() {
        if (commandStack.canRedo()) {
            commandStack.redo();
        }
    }

    /**
     * Discard all pending local edits back to the base version (there is no undo of <em>committed</em> work). Reverts
     * the SDK {@link ProjectSpace}; re-materialize the editor's resource afterward (as {@link #applyIncoming} does) so
     * the view reflects the reverted model.
     */
    public void revertToBase() {
        space.revert();
    }

    /**
     * Apply an incoming server update / merge result to the model. No recorder suspension is needed: a
     * {@link CommandStackChangeRecorder} records only command-stack transactions, so changes applied directly (not
     * through {@link #commandStack()}) are never echoed back as fresh local edits (features 1 and 4). Had this used a
     * {@code NotificationChangeRecorder}, you would {@code suspend()/resume()} around the mutation instead.
     */
    public void applyIncoming(Runnable mutation) {
        mutation.run();
    }

    // --- EditActivity (feature 5) -----------------------------------------------------------------------------------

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
        recorder.uninstall();
        adapterFactory.dispose();
    }
}
