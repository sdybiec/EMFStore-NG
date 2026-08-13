package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.Project;

import java.util.Collection;
import java.util.List;
import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.CreateChildCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.ITreeItemContentProvider;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.edit.provider.resource.ResourceItemProviderAdapterFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Characterises adding a child to a large model in the reflective editor. Adding one Writer to a Library holding
 * thousands was reported as a 20-second, CPU-bound operation. These tests localize that cost and pin the premise
 * the UI fix relies on:
 *
 * <ul>
 *   <li>the record path (command → {@link NotificationChangeRecorder} → {@link ProjectSpace}) does <b>constant</b>
 *       work per edit — the same two operations whether the Library has a thousand writers or sixteen thousand — so
 *       the blow-up is not here but in the tree's full {@code refresh(parent)} on every change;</li>
 *   <li>a reflective containment parent's tree children are the child {@code EObject}s themselves, not wrappers, so
 *       an incremental {@code viewer.add(parent, child)} of the notified value is correct — the basis for
 *       {@code IncrementalTreeContentProvider} replacing the full refresh.</li>
 * </ul>
 */
class ReflectiveEditorLargeModelTest {

    @Test
    void recordingAnAddIsConstantWorkRegardlessOfModelSize() {
        assertEquals(2, pendingOpsAfterAddingOneWriter(1_000));
        assertEquals(2, pendingOpsAfterAddingOneWriter(16_000),
                "adding one child records the same create + containment-link ops at 16k as at 1k — O(1), not O(n)");
    }

    @Test
    void containmentChildrenAreRawEObjectsSoIncrementalTreeAddIsSafe() {
        Fixture f = fixture(4_000);
        ComposedAdapterFactory adapterFactory = new ComposedAdapterFactory();
        adapterFactory.addAdapterFactory(new ResourceItemProviderAdapterFactory());
        adapterFactory.addAdapterFactory(new ReflectiveItemProviderAdapterFactory());
        try {
            ITreeItemContentProvider provider =
                    (ITreeItemContentProvider) adapterFactory.adapt(f.library, ITreeItemContentProvider.class);
            Collection<?> children = provider.getChildren(f.library);
            assertEquals(4_000, children.size());
            assertTrue(children.stream().allMatch(EObject.class::isInstance),
                    "containment children are raw EObjects — so viewer.add(parent, notifiedValue) matches the tree");
            assertTrue(children.contains(((List<?>) f.library.eGet(f.writers)).get(0)),
                    "the tree child is the model element itself, no item-provider wrapper");
        } finally {
            adapterFactory.dispose();
        }
    }

    // ---- fixture ---------------------------------------------------------------

    private int pendingOpsAfterAddingOneWriter(int writerCount) {
        Fixture f = fixture(writerCount);
        ProjectSpace space = new ProjectSpace("p", f.project);

        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet(f.metamodel);
        XMIResource resource = mapper.toResource(EmfModelMapper.domainOnly(f.project), f.metamodel, rs,
                URI.createURI("live.xmi"));
        new NotificationChangeRecorder(resource).install(space);

        ComposedAdapterFactory adapterFactory = new ComposedAdapterFactory();
        adapterFactory.addAdapterFactory(new ResourceItemProviderAdapterFactory());
        adapterFactory.addAdapterFactory(new ReflectiveItemProviderAdapterFactory());
        AdapterFactoryEditingDomain domain =
                new AdapterFactoryEditingDomain(adapterFactory, new BasicCommandStack(), rs);

        EObject library = resource.getContents().get(0);
        domain.getCommandStack().execute(CreateChildCommand.create(
                domain, library, domain.getNewChildDescriptors(library, null).iterator().next(), List.of(library)));
        adapterFactory.dispose();
        return space.pendingOperations().size();
    }

    private record Fixture(EPackage metamodel, EReference writers, EObject library, Project project) {
    }

    private Fixture fixture(int writerCount) {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EClass writer = f.createEClass();
        writer.setName("Writer");
        EAttribute wname = f.createEAttribute();
        wname.setName("name");
        wname.setEType(EcorePackage.Literals.ESTRING);
        writer.getEStructuralFeatures().add(wname);

        EClass libraryClass = f.createEClass();
        libraryClass.setName("Library");
        EReference writers = f.createEReference();
        writers.setName("writers");
        writers.setContainment(true);
        writers.setUpperBound(-1);
        writers.setEType(writer);
        libraryClass.getEStructuralFeatures().add(writers);

        EPackage pkg = f.createEPackage();
        pkg.setName("lib");
        pkg.setNsPrefix("lib");
        pkg.setNsURI("http://example.com/lib/1.0.0");
        pkg.getEClassifiers().add(writer);
        pkg.getEClassifiers().add(libraryClass);

        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet src = mapper.newResourceSet(pkg);
        XMIResource srcRes = (XMIResource) src.createResource(URI.createURI("src.xmi"));
        EObject library = EcoreUtil.create(libraryClass);
        @SuppressWarnings("unchecked")
        List<EObject> list = (List<EObject>) library.eGet(writers);
        for (int i = 0; i < writerCount; i++) {
            EObject w = EcoreUtil.create(writer);
            w.eSet(wname, "Writer " + i);
            list.add(w);
        }
        srcRes.getContents().add(library);
        Project project = mapper.toStructuredProject(srcRes, "Library", "http://example.com/lib/1.0.0");
        return new Fixture(pkg, writers, library, project);
    }
}
