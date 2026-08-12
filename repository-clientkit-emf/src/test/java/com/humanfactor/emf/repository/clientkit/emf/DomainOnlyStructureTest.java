package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.directory.DirectoryFacade;
import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import org.junit.jupiter.api.Test;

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
}
