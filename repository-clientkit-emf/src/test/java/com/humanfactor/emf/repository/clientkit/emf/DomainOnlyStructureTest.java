package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.client.workspace.directory.DirectoryFacade;
import com.humanfactor.emf.repository.client.workspace.directory.FolderDeletePolicy;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link EmfModelMapper#domainOnly} — the domain-only view that lets {@link EmfModelMapper#toResource} map a project
 * carrying the reserved structure (spec §6) under a single domain metamodel that does not define the reserved types.
 */
class DomainOnlyStructureTest {

    @Test
    void isANoOpWhenTheProjectHasNoReservedStructure() {
        InMemoryProject domain = new InMemoryProject();
        domain.addElement(ModelElement.create(ModelElementId.fromString("lib"), "Library"));

        assertSame(domain, EmfModelMapper.domainOnly(domain), "no structure → returned unchanged");
    }

    @Test
    void stripsTheReservedStructureButKeepsTheDomain() {
        ModelElementId root = ModelElementId.fromString("lib");
        InMemoryProject domain = new InMemoryProject();
        domain.addElement(ModelElement.create(root, "Library"));
        // Add a ProjectStructure root + Model node the authoritative way.
        ProjectSpace space = new ProjectSpace("p", domain);
        ModelElementId modelNode = new DirectoryFacade(space).createModel("", "Lib", root);

        Project result = EmfModelMapper.domainOnly(space.project());

        assertTrue(result.contains(root), "the domain root survives");
        assertFalse(result.contains(Structure.STRUCTURE_ROOT), "the structure root is stripped");
        assertFalse(result.contains(modelNode), "the model node is stripped");
    }

    @Test
    void addEmptyModelAddsABrowsableModelNodeWithADefaultRoot() {
        // A dynamic metamodel with a root class.
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("m");
        pkg.setNsPrefix("m");
        pkg.setNsURI("http://example.com/m");
        EClass rootClass = EcoreFactory.eINSTANCE.createEClass();
        rootClass.setName("Root");
        pkg.getEClassifiers().add(rootClass);

        // A fresh project (no structure yet) — addEmptyModel materializes the structure root on demand.
        ProjectSpace space = new ProjectSpace("p", new InMemoryProject());
        ModelElementId modelNode = EmfModelMapper.addEmptyModel(space, pkg, rootClass, "", "Blank");

        DirectoryFacade directory = new DirectoryFacade(space);
        List<DirNode> top = directory.list("");
        assertEquals(1, top.size(), "the new model is browsable");
        assertEquals(NodeKind.MODEL, top.get(0).kind());
        assertEquals("Blank", top.get(0).name());
        assertTrue(space.project().contains(modelNode), "the model node exists");
    }

    @Test
    void revertDiscardsAPendingModelAddition() {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("m");
        pkg.setNsPrefix("m");
        pkg.setNsURI("http://example.com/m");
        EClass rootClass = EcoreFactory.eINSTANCE.createEClass();
        rootClass.setName("Root");
        pkg.getEClassifiers().add(rootClass);

        ProjectSpace space = new ProjectSpace("p", new InMemoryProject());
        EmfModelMapper.addEmptyModel(space, pkg, rootClass, "", "First");
        space.clearPending(); // simulate a commit — "First" is now the base
        assertEquals(1, new DirectoryFacade(space).list("").size());

        EmfModelMapper.addEmptyModel(space, pkg, rootClass, "", "Second");
        assertEquals(2, new DirectoryFacade(space).list("").size());
        assertTrue(space.hasPendingOperations());

        space.revert();

        assertFalse(space.hasPendingOperations(), "pending is cleared");
        assertEquals(1, new DirectoryFacade(space).list("").size(),
                "the uncommitted model is gone; the committed one remains");
    }

    @Test
    void deletingAModelNodeRemovesItFromTheBrowseTree() {
        // The Delete Model action's core operation: DirectoryFacade.delete on a model node.
        ModelElementId root = ModelElementId.fromString("lib");
        InMemoryProject domain = new InMemoryProject();
        domain.addElement(ModelElement.create(root, "Library"));
        DirectoryFacade directory = new DirectoryFacade(new ProjectSpace("p", domain));
        ModelElementId modelNode = directory.createModel("", "Lib", root);
        assertEquals(1, directory.list("").size(), "the model is browsable before deletion");

        directory.delete(modelNode, FolderDeletePolicy.REQUIRE_EMPTY);

        assertTrue(directory.list("").isEmpty(), "the model node is gone from the browse tree after Delete Model");
    }

    @Test
    void toStructuredProjectWrapsAnImportedResourceInABrowsableModelNode() {
        // A minimal dynamic metamodel + a one-object instance resource (the Import path shape).
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("m");
        pkg.setNsPrefix("m");
        pkg.setNsURI("http://example.com/m");
        EClass thing = EcoreFactory.eINSTANCE.createEClass();
        thing.setName("Thing");
        EAttribute name = EcoreFactory.eINSTANCE.createEAttribute();
        name.setName("name");
        name.setEType(EcorePackage.Literals.ESTRING);
        thing.getEStructuralFeatures().add(name);
        pkg.getEClassifiers().add(thing);

        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("t.xmi"));
        EObject rootObject = EcoreUtil.create(thing);
        rootObject.eSet(name, "root");
        resource.getContents().add(rootObject);
        resource.setID(rootObject, "root1");

        Project structured = mapper.toStructuredProject(resource, "MyModel", pkg.getNsURI());

        // One browsable Model node under the project root...
        DirectoryFacade directory = new DirectoryFacade(new ProjectSpace("p", structured));
        List<DirNode> top = directory.list("");
        assertEquals(1, top.size());
        assertEquals(NodeKind.MODEL, top.get(0).kind());
        assertEquals("MyModel", top.get(0).name());
        // ...whose node records its metamodel URI — this is what Open Model reads to skip the metamodel prompt.
        ModelElement modelNode = structured.element(top.get(0).id());
        assertEquals(pkg.getNsURI(), modelNode.getAttribute(Structure.METAMODEL_NS_URI));
        // ...and domainOnly strips it back to just the imported object, so the editor/export map cleanly.
        Project domain = EmfModelMapper.domainOnly(structured);
        assertTrue(domain.contains(ModelElementId.fromString("root1")));
        assertFalse(domain.contains(Structure.STRUCTURE_ROOT));
    }
}
