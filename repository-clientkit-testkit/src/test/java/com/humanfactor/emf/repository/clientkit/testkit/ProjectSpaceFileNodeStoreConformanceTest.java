package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.files.FileNodeStore;
import com.humanfactor.emf.repository.clientkit.files.ProjectSpaceFileNodeStore;
import com.humanfactor.emf.repository.model.InMemoryProject;

/**
 * The production {@link ProjectSpaceFileNodeStore} satisfies the same {@link FileNodeStoreContract} as the fake.
 * It records structure changes onto a {@link ProjectSpace} locally, so the contract runs server-free — no commit
 * is needed to observe add/list/replace/remove and referenced-hash tracking.
 */
class ProjectSpaceFileNodeStoreConformanceTest extends FileNodeStoreContract {

    @Override
    protected FileNodeStore store() {
        return new ProjectSpaceFileNodeStore(new ProjectSpace("P", new InMemoryProject()));
    }
}
