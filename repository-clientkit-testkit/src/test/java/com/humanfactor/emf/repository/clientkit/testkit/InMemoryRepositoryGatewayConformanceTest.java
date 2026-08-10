package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.repo.RepositoryGateway;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.version.VersionId;

/** The in-memory {@link RepositoryGateway} fake satisfies the shared {@link RepositoryGatewayContract}. */
class InMemoryRepositoryGatewayConformanceTest extends RepositoryGatewayContract {

    private final InMemoryRepositoryGateway gateway = new InMemoryRepositoryGateway()
            .add(PROJECT_A, VersionId.of("1"))
            .add(PROJECT_B, VersionId.of("1"));

    @Override
    protected RepositoryGateway gateway() {
        return gateway;
    }

    @Override
    protected SessionId session() {
        return new SessionId("test-session");
    }
}
