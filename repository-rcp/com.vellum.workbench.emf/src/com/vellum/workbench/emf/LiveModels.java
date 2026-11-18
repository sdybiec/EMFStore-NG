package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack;
import java.util.IdentityHashMap;
import java.util.Map;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;

/**
 * <b>The editing state of a live model, shared by every editor showing it</b> (the shared-model work's slice 3).
 *
 * <p>An editor over a copy owned everything about its copy: the resource, an editing domain, a command stack and a
 * recorder, built at open and thrown away at close. An editor over a <em>live</em> model owns none of the model, which
 * belongs to the space, and must not own the recorder either: two editors on one model (two {@code Model} nodes of one
 * metamodel in one project, which a live project holds in one resource) would each install a recorder on the same
 * resource, and every edit would be recorded twice. So the recorder, the command stack it listens to, and the editing
 * domain they serve exist once per live resource, held here and counted: the first editor builds them, the last one
 * to close takes them down. Undo is shared accordingly, which is EMF's own model for several views of one domain.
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
        // The domain registered itself on the live resource set, which outlives every editor: take it off again, or
        // the next editor's domain would be the second provider on that set and EMF would hand out the first.
        shared.editingDomain.getResourceSet().eAdapters().removeIf(adapter -> adapter instanceof IEditingDomainProvider
                provider && provider.getEditingDomain() == shared.editingDomain);
        shared.adapterFactory.dispose();
    }

    /** How many live resources have shared state now; for tests. */
    static int held() {
        return SHARED.size();
    }
}
