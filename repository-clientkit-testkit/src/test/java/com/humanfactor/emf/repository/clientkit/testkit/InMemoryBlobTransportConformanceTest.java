package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.files.BlobTransport;

/** The in-memory {@link BlobTransport} fake satisfies the shared {@link BlobTransportContract}. */
class InMemoryBlobTransportConformanceTest extends BlobTransportContract {

    private final InMemoryBlobTransport transport = new InMemoryBlobTransport();

    @Override
    protected BlobTransport transport() {
        return transport;
    }
}
