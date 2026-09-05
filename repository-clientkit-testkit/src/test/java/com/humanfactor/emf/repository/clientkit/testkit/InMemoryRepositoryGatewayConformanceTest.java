package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.repo.RepositoryGateway;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.version.VersionId;

/** The in-memory {@link RepositoryGateway} fake satisfies the shared {@link RepositoryGatewayContract}. */
class InMemoryRepositoryGatewayConformanceTest extends RepositoryGatewayContract {

    private static final String PRINCIPAL = "tester";

    private final InMemoryRepositoryGateway gateway = new InMemoryRepositoryGateway()
            .add(PROJECT_A, VersionId.of("1"))
            .add(PROJECT_B, VersionId.of("1"))
            .contentType(PROJECT_A, CONTENT_TYPE_A) // ADR 0014 — pinned by the contract
            .grant(PROJECT_A, PRINCIPAL, Role.ADMIN) // the seeding principal administers both, as on a real server
            .grant(PROJECT_B, PRINCIPAL, Role.ADMIN);

    @Override
    protected RepositoryGateway gateway() {
        return gateway;
    }

    @Override
    protected SessionId session() {
        return new SessionId("test-session");
    }

    @Override
    protected String principal() {
        return PRINCIPAL;
    }
}
