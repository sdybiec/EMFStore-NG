package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.clientkit.emf.ItemProviderLabeller;
import com.humanfactor.emf.repository.clientkit.emf.VellumReflectiveItemProviderAdapterFactory;
import com.humanfactor.emf.repository.clientkit.sync.ElementLabellers;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.resource.ResourceItemProviderAdapterFactory;

/**
 * The change trees' labels while any {@link VellumEmfEditingSession} is open: one {@link ItemProviderLabeller}, shared
 * by every open session and installed in {@link ElementLabellers} from the first session's opening to the last one's
 * closing.
 *
 * <p><b>Why shared and counted, not one per session.</b> {@link ElementLabellers} holds one labeller for the process,
 * and an SDK host may have several sessions open. Each session installing its own would leave the last one opened in
 * place and take it away when that session closed, leaving the others unlabelled; each labeller over its session's own
 * adapter factory would stop working when that factory was disposed. So one labeller, with an adapter factory of its own
 * that no session disposes, knows the metamodels of every open session.
 *
 * <p><b>The host's labeller wins.</b> If one is already installed when the first session opens, it is left alone and
 * nothing is installed; and closing the last session takes away only the labeller installed here, never one the host
 * installed since.
 */
final class SessionLabels {

    private static final Map<VellumEmfEditingSession, Supplier<List<EPackage>>> OPEN = new IdentityHashMap<>();
    private static ComposedAdapterFactory factory;
    private static ItemProviderLabeller labeller;

    private SessionLabels() {
    }

    /** {@code session} has opened over {@code resource}; label its metamodels' elements while it stays open. */
    static synchronized void opened(VellumEmfEditingSession session, Resource resource) {
        OPEN.put(session, () -> metamodelsOf(resource));
        if (labeller == null) {
            ComposedAdapterFactory candidate =
                    new ComposedAdapterFactory(ComposedAdapterFactory.Descriptor.Registry.INSTANCE);
            candidate.addAdapterFactory(new ResourceItemProviderAdapterFactory());
            candidate.addAdapterFactory(new VellumReflectiveItemProviderAdapterFactory());
            ItemProviderLabeller ours = new ItemProviderLabeller(candidate, SessionLabels::openMetamodels);
            if (ElementLabellers.installIfAbsent(ours)) {
                factory = candidate;
                labeller = ours;
            } else {
                candidate.dispose(); // the host chose its own labels
            }
        }
    }

    /** {@code session} has closed; when it was the last, take away what was installed here. */
    static synchronized void closed(VellumEmfEditingSession session) {
        OPEN.remove(session);
        if (OPEN.isEmpty() && labeller != null) {
            ElementLabellers.uninstall(labeller); // a no-op if the host has replaced it since
            factory.dispose();
            factory = null;
            labeller = null;
        }
    }

    /** The metamodels of every open session, asked afresh so a session opened later is covered. */
    private static synchronized List<EPackage> openMetamodels() {
        Set<EPackage> all = new LinkedHashSet<>();
        for (Supplier<List<EPackage>> session : OPEN.values()) {
            all.addAll(session.get());
        }
        return new ArrayList<>(all);
    }

    /**
     * A session's metamodels: those its resource set registers ({@code EmfModelMapper.newResourceSet} registers the
     * one it was given), and those of the resource's root objects, for a resource set that registers none.
     */
    static List<EPackage> metamodelsOf(Resource resource) {
        Set<EPackage> found = new LinkedHashSet<>();
        ResourceSet resourceSet = resource.getResourceSet();
        if (resourceSet != null) {
            EPackage.Registry registry = resourceSet.getPackageRegistry();
            for (String nsUri : new ArrayList<>(registry.keySet())) {
                EPackage metamodel = registry.getEPackage(nsUri);
                if (metamodel != null) {
                    found.add(metamodel);
                }
            }
        }
        for (EObject root : resource.getContents()) {
            found.add(root.eClass().getEPackage());
        }
        return new ArrayList<>(found);
    }
}
