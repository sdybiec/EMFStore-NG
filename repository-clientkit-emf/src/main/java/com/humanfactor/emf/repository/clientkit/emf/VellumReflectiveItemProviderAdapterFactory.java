package com.humanfactor.emf.repository.clientkit.emf;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.common.command.CompoundCommand;
import org.eclipse.emf.common.command.UnexecutableCommand;
import org.eclipse.emf.common.notify.Adapter;
import org.eclipse.emf.common.notify.AdapterFactory;
import org.eclipse.emf.common.notify.Notifier;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import org.eclipse.emf.edit.command.CommandParameter;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.provider.ReflectiveItemProvider;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;

/**
 * EMF's reflective item providers, with removal of a feature-map row that works on a dynamic model.
 *
 * <p><b>What it fixes.</b> Selecting a borrowed or returned book in the Gutenberg library threw
 * {@code ClassCastException: ContainmentUpdatingFeatureMapEntry cannot be cast to InternalEObject}, because selecting a
 * row asks the Delete action whether it could run. {@code ItemProviderAdapter.factorRemoveCommand} finds which feature
 * holds each selected object by asking every child list in turn whether it {@code contains} it. A feature-map row is
 * selected as its {@link FeatureMap.Entry}. On a generated model the library's {@code writers} list answers that with
 * false, because its element class is {@code Writer}; a dynamic model's list, the kind a metamodel loaded from an
 * {@code .ecore} gets, takes any object as an instance, and once it holds more than four elements it casts the entry to
 * {@code InternalEObject}. Reproduced with EMF 2.40 alone, from the sample's own files, with no Vellum code loaded.
 *
 * <p><b>The fix.</b> Entries are factored here, each to the feature map that holds it, and only the rest go to EMF. A
 * feature map answers {@code contains} for an entry correctly, and the removal itself is EMF's own
 * {@code createRemoveCommand} on that feature map, which is what a generated model reaches. Only removal needs this:
 * EMF.Edit's move and add do not search the child lists.
 *
 * <p><b>Reported upstream, with a fix.</b> The defect is in {@code EcoreEList.contains}, and a one-line guard there fixes
 * this symptom with EMF.Edit unchanged. The issue text, the patch against EMF master and a test are in
 * {@code docs/upstream/emf-ecoreelist-contains}. Once an EMF release carries it, this class can go:
 * {@code AFeatureMapRowOfADynamicModelCanBeRemovedTest} pins EMF's throwing and will fail to say so.
 *
 * <p>Use it wherever {@link ReflectiveItemProviderAdapterFactory} would be used; it adapts exactly what that does. The
 * workbench's two editors and the SDK's plain-SWT editing session do.
 *
 * <p><b>EMF.Edit is optional for this module.</b> Only this class needs it, so the dependency is {@code optional} in
 * Maven and the import is {@code resolution:=optional} in OSGi: a client that maps models without editing them in an
 * EMF.Edit tree pulls nothing new, and one that uses this class has EMF.Edit already, because it is building an
 * EMF.Edit editor.
 */
public class VellumReflectiveItemProviderAdapterFactory extends ReflectiveItemProviderAdapterFactory {

    private final ReflectiveItemProvider provider = new FeatureMapAwareItemProvider(this);

    @Override
    public Adapter createAdapter(Notifier target) {
        return provider;
    }

    /** The reflective provider, with feature-map entries factored before EMF searches the child lists. */
    static class FeatureMapAwareItemProvider extends ReflectiveItemProvider {

        FeatureMapAwareItemProvider(AdapterFactory adapterFactory) {
            super(adapterFactory);
        }

        @Override
        protected Command factorRemoveCommand(EditingDomain domain, CommandParameter commandParameter) {
            Collection<?> collection = commandParameter.getCollection();
            EObject owner = commandParameter.getEOwner();
            if (collection == null || owner == null) {
                return super.factorRemoveCommand(domain, commandParameter);
            }
            Map<EStructuralFeature, List<Object>> entries = new LinkedHashMap<>();
            List<Object> rest = new ArrayList<>();
            for (Object object : collection) {
                if (object instanceof FeatureMap.Entry entry) {
                    EStructuralFeature map = featureMapHolding(owner, entry);
                    if (map == null) {
                        return UnexecutableCommand.INSTANCE; // not a row of this owner: EMF would not remove it either
                    }
                    entries.computeIfAbsent(map, holding -> new ArrayList<>()).add(entry);
                } else {
                    rest.add(object);
                }
            }
            if (entries.isEmpty()) {
                return super.factorRemoveCommand(domain, commandParameter);
            }
            CompoundCommand remove = new CompoundCommand(CompoundCommand.MERGE_COMMAND_ALL);
            for (Map.Entry<EStructuralFeature, List<Object>> map : entries.entrySet()) {
                remove.append(createRemoveCommand(domain, owner, map.getKey(), map.getValue()));
            }
            if (!rest.isEmpty()) {
                remove.append(super.factorRemoveCommand(domain, new CommandParameter(owner, null, rest)));
            }
            return remove.unwrap();
        }

        /** The feature-map child feature of {@code owner} whose map holds {@code entry}, or {@code null}. */
        private EStructuralFeature featureMapHolding(EObject owner, FeatureMap.Entry entry) {
            for (EStructuralFeature feature : getChildrenFeatures(owner)) {
                if (FeatureMapUtil.isFeatureMap(feature) && ((FeatureMap) owner.eGet(feature)).contains(entry)) {
                    return feature;
                }
            }
            return null;
        }
    }
}
