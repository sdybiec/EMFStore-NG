package com.humanfactor.emf.repository.server.tag;

/** {@link InMemoryTagStore} against the shared contract — the embedded default, node-local by design. */
class InMemoryTagStoreConformanceTest extends TagStoreContract {

    private final TagStore store = new InMemoryTagStore();

    @Override
    protected TagStore store() {
        return store;
    }
}
