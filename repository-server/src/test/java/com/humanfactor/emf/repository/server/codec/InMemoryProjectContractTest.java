package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.Project;
import java.util.List;

/**
 * The reference implementation against the contract, run <b>first</b>.
 *
 * <p>A contract written beside a new implementation and only ever run against it is a description of that
 * implementation, not a contract. This is what makes the clauses claims about {@code Project} rather than about
 * {@code BlobBackedProject}: every one of them is satisfied by the implementation that has been in production all
 * along, and the ones that were not would have been findings about it.
 */
class InMemoryProjectContractTest extends ProjectContract {

    @Override
    protected Project projectOf(List<ModelElement> elements) {
        InMemoryProject project = new InMemoryProject();
        elements.forEach(project::addElement);
        return project;
    }
}
