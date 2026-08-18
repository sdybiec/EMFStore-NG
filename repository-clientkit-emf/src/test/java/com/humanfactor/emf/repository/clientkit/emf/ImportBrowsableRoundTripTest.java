package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.model.Project;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end check of the Import Model onboarding path exactly as the RCP drives it, minus SWT: map an EMF resource
 * to a structured project ({@link EmfModelMapper#toStructuredProject}), register it as a LOCAL project through
 * {@link WorkspaceView#createLocal}, then browse it through {@link ProjectSpaceView#list} — the same call the Model
 * Explorer's content provider makes to populate the tree. Proves an imported model shows a browsable model node,
 * and that it survives a workspace reload (a fresh {@link WorkspaceView} over the same store).
 */
class ImportBrowsableRoundTripTest {

    @Test
    void anImportedModelIsBrowsableUnderItsProjectAndReopens(@TempDir Path workspaceRoot) {
        // 1) A small dynamic metamodel + a two-object instance resource (a "Catalog" with one "Item").
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("shop");
        pkg.setNsPrefix("shop");
        pkg.setNsURI("http://example.com/shop");
        EClass catalog = EcoreFactory.eINSTANCE.createEClass();
        catalog.setName("Catalog");
        EClass item = EcoreFactory.eINSTANCE.createEClass();
        item.setName("Item");
        EAttribute itemName = EcoreFactory.eINSTANCE.createEAttribute();
        itemName.setName("name");
        itemName.setEType(EcorePackage.Literals.ESTRING);
        item.getEStructuralFeatures().add(itemName);
        org.eclipse.emf.ecore.EReference items = EcoreFactory.eINSTANCE.createEReference();
        items.setName("items");
        items.setEType(item);
        items.setContainment(true);
        items.setUpperBound(-1);
        catalog.getEStructuralFeatures().add(items);
        pkg.getEClassifiers().add(catalog);
        pkg.getEClassifiers().add(item);

        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("catalog.xmi"));
        EObject catalogObject = EcoreUtil.create(catalog);
        EObject itemObject = EcoreUtil.create(item);
        itemObject.eSet(itemName, "Widget");
        @SuppressWarnings("unchecked")
        List<EObject> itemList = (List<EObject>) catalogObject.eGet(items);
        itemList.add(itemObject);
        resource.getContents().add(catalogObject);
        resource.setID(catalogObject, "cat1");
        resource.setID(itemObject, "item1");

        // 2) The Import handler's mapping step: wrap the domain in the reserved structure.
        Project structured = mapper.toStructuredProject(resource, "catalog", pkg.getNsURI());

        // 3) The Import handler's registration step: create a durable LOCAL project.
        WorkspaceView workspace = WorkspaceView.atRoot(workspaceRoot);
        workspace.restore();
        workspace.createLocal("catalog", "catalog", structured);

        // 4) What the Model Explorer shows: ProjectSpaceView.list("") → one browsable Model node.
        ProjectSpaceView node = workspace.project("catalog").orElseThrow();
        List<DirNode> top = node.list("");
        assertEquals(1, top.size(), "one model node under the imported project");
        assertEquals(NodeKind.MODEL, top.get(0).kind());
        assertEquals("catalog", top.get(0).name());

        // 5) It survives a workspace reload (fresh model over the same store), like a workbench restart.
        WorkspaceView reopened = WorkspaceView.atRoot(workspaceRoot);
        reopened.restore();
        ProjectSpaceView reloadedNode = reopened.project("catalog").orElseThrow();
        List<DirNode> reloadedTop = reloadedNode.list("");
        assertEquals(1, reloadedTop.size(), "the model node persists across a reload");
        assertEquals(NodeKind.MODEL, reloadedTop.get(0).kind());
        assertTrue(reloadedNode.open().project().contains(
                        com.humanfactor.emf.repository.model.ModelElementId.fromString("item1")),
                "the imported domain content is intact after reload");
    }
}
