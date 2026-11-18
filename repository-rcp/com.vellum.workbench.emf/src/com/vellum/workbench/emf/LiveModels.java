package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack;
import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.IdentityHashMap;
import java.util.Map;
import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

/**
 * <b>The editing state of a live model, shared by every editor showing it</b> (the shared-model work's slice 3).
 *
 * <p>An editor over a copy owned everything about its copy: the resource, an editing domain, a command stack and a
 * recorder, built at open and thrown away at close. An editor over a <em>live</em> model owns none of the model, which
 * belongs to the space, and must not own the recorder either: two editors on one model (two {@code Model} nodes of one
 * metamodel in one project, which a live project holds in one resource) would each install a recorder on the same
 * resource, and every edit would be recorded twice. So the recorder, the command stack it listens to, and the editing
 * domain they serve exist once per live resource, held here and counted: the first editor builds them, the last one
 * to close takes them down, and never unloads the model. Undo is shared accordingly, which is EMF's own model for
 * several views of one domain.
 *
 * <h2>Lent to a generated editor (slice 4)</h2>
 * A generated editor builds its own resource set and command stack and cannot be handed either, and a resource belongs
 * to exactly one resource set. So the {@code vellum:} factory <em>lends</em> it the live resource: EMF moves the
 * resource into the editor's set when the factory returns it, under the {@code vellum:} URI the editor asked for, and
 * it goes home, to the project's set under its own URI, when that editor closes. While it is lent, its objects are the
 * editor's objects, which is the point. Lending installs a notification recorder at once, so an editor nothing else
 * binds still records; {@code ModelEditorOpener} upgrades it to the editor's own command stack, as it does for a copy.
 *
 * <p><b>One kind of editor per live model at a time.</b> A lent model has the generated editor's stack and a shared
 * one has the reflective editors', and two stacks would mean two recorders on one resource. So a live model already
 * shared is not lent, one already lent is not shared or lent again, and the refusal says which editor to close.
 *
 * <p><b>Display thread only</b>, which is the thread a live model is confined to; nothing here locks.
 */
final class LiveModels {

    /** What an editor of a live resource uses, and how many editors are using it. */
    static final class Shared {
        final ComposedAdapterFactory adapterFactory;
        final AdapterFactoryEditingDomain editingDomain;
        final CommandStackChangeRecorder recorder;
        private int editors;

        private Shared(ComposedAdapterFactory adapterFactory, AdapterFactoryEditingDomain editingDomain,
                       CommandStackChangeRecorder recorder) {
            this.adapterFactory = adapterFactory;
            this.editingDomain = editingDomain;
            this.recorder = recorder;
        }
    }

    private static final Map<Resource, Shared> SHARED = new IdentityHashMap<>();

    /** A live resource on loan to a generated editor: where it lives, under what URI, and its recorder there. */
    private static final class Lent {
        final ProjectSpace space;
        final ResourceSet home;
        final URI homeUri;
        ChangeRecorder recorder;
        CommandStack boundStack; // the stack the recorder groups by, once ModelEditorOpener has bound one

        Lent(ProjectSpace space, ResourceSet home, URI homeUri) {
            this.space = space;
            this.home = home;
            this.homeUri = homeUri;
        }
    }

    private static final Map<Resource, Lent> LENT = new IdentityHashMap<>();

    private LiveModels() {
    }

    /**
     * Whether {@code resource} is one of {@code space}'s live models rather than a copy of it: the test for whether an
     * editor writes through.
     */
    static boolean isLive(ProjectSpace space, XMIResource resource) {
        return space.project() instanceof StructuredEmfProject structured && structured.resources().contains(resource);
    }

    /**
     * The shared editing state of {@code resource}, built on first use: a command stack, an editing domain over the
     * resource's own resource set, and a recorder installed on {@code space}. Counted; pair with {@link #release}.
     */
    static Shared acquire(XMIResource resource, ProjectSpace space, ComposedAdapterFactory newFactory) {
        if (LENT.containsKey(resource)) {
            newFactory.dispose();
            throw new IllegalStateException(openElsewhere(resource, "a generated editor"));
        }
        Shared shared = SHARED.get(resource);
        if (shared == null) {
            VellumCommandStack commands = new VellumCommandStack();
            AdapterFactoryEditingDomain domain =
                    new AdapterFactoryEditingDomain(newFactory, commands, resource.getResourceSet());
            CommandStackChangeRecorder recorder =
                    RecorderSettings.configured(new CommandStackChangeRecorder(resource, commands));
            recorder.install(space); // writes through: records the user's edits without applying them again
            shared = new Shared(newFactory, domain, recorder);
            SHARED.put(resource, shared);
        } else {
            newFactory.dispose(); // the editor built one in case it was first; it was not
        }
        shared.editors++;
        return shared;
    }

    /** One editor of {@code resource} has closed; the last one takes the shared state down. Never unloads the model. */
    static void release(Resource resource) {
        Shared shared = SHARED.get(resource);
        if (shared == null || --shared.editors > 0) {
            return;
        }
        SHARED.remove(resource);
        shared.recorder.uninstall();
        // Nothing to take off the live resource set: an editing domain handed an existing resource set registers no
        // provider on it. (A first version removed one here; TwoEditorsOfOneLiveModelRecordOnceTest found none there.)
        shared.adapterFactory.dispose();
    }

    /** How many live resources have shared state now; for tests. */
    static int held() {
        return SHARED.size();
    }

    // --- lending to a generated editor --------------------------------------------------------------------------

    /**
     * The live resource the {@code vellum:} URI {@code uri} names, lent: null when its space is not live (live
     * spaces are off, the project is not checked out, or it holds nothing of that metamodel yet), in which case the
     * factory builds a copy as before. Its URI becomes {@code uri}; the caller's resource set takes it in.
     *
     * @throws IllegalStateException when the model is open in another editor, naming which kind to close
     */
    static XMIResource lend(URI uri) {
        VellumModelUri id = VellumModelUri.parse(uri);
        ProjectSpace space = spaceOf(id.projectId());
        XMIResource live = space == null ? null : liveResourceOf(space, id.nsUri());
        if (live == null || !live.isLoaded()) {
            return null; // nothing live to lend, or an empty resource EMF would try to load from the vellum: URI
        }
        if (SHARED.containsKey(live)) {
            throw new IllegalStateException(openElsewhere(live, "the reflective editor"));
        }
        healIfItsHolderIsGone(live);
        if (LENT.containsKey(live)) {
            throw new IllegalStateException(openElsewhere(live, "another generated editor"));
        }
        Lent lent = new Lent(space, live.getResourceSet(), live.getURI());
        LENT.put(live, lent);
        live.setURI(uri);
        lent.recorder = new NotificationChangeRecorder(live); // until ModelEditorOpener binds the editor's stack
        lent.recorder.install(space);
        returnWhenItsEditorCloses(live);
        return live;
    }

    /**
     * Records {@code resource}'s edits per command of {@code stack}, if it is lent; false if it is not, so the caller
     * deals with it as a copy. The counterpart of {@code VellumLiveResource#bindCommandStack}, with the same refusal.
     */
    static boolean bindLent(Resource resource, String editorId, CommandStack stack) {
        Lent lent = LENT.get(resource);
        if (lent == null) {
            return false;
        }
        if (!(stack instanceof VellumCommandStack nesting)) {
            throw new UnsupportedCommandStackException(editorId, stack);
        }
        if (lent.boundStack == stack) {
            return true;
        }
        lent.recorder.uninstall();
        lent.recorder = RecorderSettings.configured(new CommandStackChangeRecorder((XMIResource) resource, nesting));
        lent.recorder.install(lent.space);
        lent.boundStack = stack;
        return true;
    }

    /**
     * Why the model {@code projectId}/{@code nsUri} cannot open in an editor of the kind {@code generated} says, or null
     * when it can: it is live and already held by the other kind (or, for a generated editor, by another one). Asked
     * before an open, so the user is told plainly instead of shown the error page a refused {@code init} leaves.
     */
    static String refusal(String projectId, String nsUri, boolean generated) {
        ProjectSpace space = spaceOf(projectId);
        XMIResource live = space == null ? null : liveResourceOf(space, nsUri);
        if (live == null) {
            return null;
        }
        healIfItsHolderIsGone(live);
        if (LENT.containsKey(live)) {
            return openElsewhere(live, generated ? "another generated editor" : "a generated editor");
        }
        return generated && SHARED.containsKey(live) ? openElsewhere(live, "the reflective editor") : null;
    }

    private static ProjectSpace spaceOf(String projectId) {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        if (workspace == null || !workspace.isLoaded()) {
            return null;
        }
        ProjectSpaceView node = workspace.project(projectId).orElse(null);
        return node == null ? null : node.open();
    }

    private static XMIResource liveResourceOf(ProjectSpace space, String nsUri) {
        return space.project() instanceof StructuredEmfProject structured ? structured.resourceFor(nsUri) : null;
    }

    /** Whether {@code resource} is on loan to a generated editor now. */
    static boolean isLent(Resource resource) {
        return LENT.containsKey(resource);
    }

    /** Takes {@code resource} back from the generated editor holding it: recorder off, home set and URI restored. */
    static void returnLent(Resource resource) {
        Lent lent = LENT.remove(resource);
        if (lent == null) {
            return;
        }
        lent.recorder.uninstall();
        resource.setURI(lent.homeUri);
        lent.home.getResources().add(resource); // moves it out of the editor's set, whose adapters let go of it
    }

    /**
     * Watches the active page for the editor that holds {@code live} closing, whichever way it was opened: by
     * {@code ModelEditorOpener}, or restored by the workbench from a persisted input, which goes through nothing of
     * ours but the factory. The holder is recognised by its editing domain's resource set holding the resource.
     */
    private static void returnWhenItsEditorCloses(Resource live) {
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        IWorkbenchPage page = window == null ? null : window.getActivePage();
        if (page == null) {
            return; // no page yet (a restore at start-up): the model stays lent until the workbench closes
        }
        page.addPartListener(new IPartListener2() {
            @Override
            public void partClosed(IWorkbenchPartReference reference) {
                if (!isLent(live)) {
                    page.removePartListener(this);
                    return;
                }
                if (reference.getPart(false) instanceof IEditingDomainProvider provider
                        && provider.getEditingDomain() != null
                        && provider.getEditingDomain().getResourceSet() == live.getResourceSet()) {
                    page.removePartListener(this);
                    returnLent(live);
                }
            }
        });
    }

    /**
     * Takes back a loan whose holder is gone. The close listener returns a loan when its editor closes, but it is
     * registered on the page active at loan time, and a loan can have no editor at all: an editor the workbench
     * restored before any page was active, or a caller that asked a resource set of its own for a {@code vellum:} URI.
     * Such a loan would stand for the rest of the session and refuse every later open of the model. So before a loan
     * refuses anything, it is checked: if no open editor's resource set holds the resource, it goes home.
     */
    private static void healIfItsHolderIsGone(Resource live) {
        if (!LENT.containsKey(live)) {
            return;
        }
        for (IWorkbenchWindow window : PlatformUI.getWorkbench().getWorkbenchWindows()) {
            for (IWorkbenchPage page : window.getPages()) {
                for (org.eclipse.ui.IEditorReference reference : page.getEditorReferences()) {
                    if (reference.getEditor(false) instanceof IEditingDomainProvider provider
                            && provider.getEditingDomain() != null
                            && provider.getEditingDomain().getResourceSet() == live.getResourceSet()) {
                        return; // its holder is open: the loan stands
                    }
                }
            }
        }
        returnLent(live);
    }

    private static String openElsewhere(Resource live, String where) {
        return "This model is already open in " + where + ". A live model is edited in one kind of editor at a time, "
                + "so that each edit is recorded once: close that editor and open this one again.";
    }
}
