package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.realtime.SpeculationTransport;

/** The in-memory speculation fleet against the seam contract. */
class InMemorySpeculationTransportConformanceTest extends SpeculationTransportContract {

    private final InMemorySpeculationHub hub = new InMemorySpeculationHub();

    @Override
    protected SpeculationTransport transportFor(String username) {
        return hub.transportFor(username);
    }
}
