package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.files.FileNodeStore;

/** The in-memory {@link FileNodeStore} fake satisfies the shared {@link FileNodeStoreContract}. */
class InMemoryFileNodeStoreConformanceTest extends FileNodeStoreContract {

    private final InMemoryFileNodeStore store = new InMemoryFileNodeStore();

    @Override
    protected FileNodeStore store() {
        return store;
    }
}
