package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.realtime.PresenceTransport;

/** The in-memory presence fleet against the seam contract. */
class InMemoryPresenceTransportConformanceTest extends PresenceTransportContract {

    private final InMemoryPresenceHub hub = new InMemoryPresenceHub();

    @Override
    protected PresenceTransport transportFor(String username) {
        return hub.transportFor(username);
    }
}
