package com.humanfactor.emf.repository.it.conformance;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.repo.RepositoryGateway;
import com.humanfactor.emf.repository.clientkit.testkit.RepositoryGatewayContract;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.SessionId;

import java.time.Instant;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/** The Hessian transport satisfies the same {@link RepositoryGatewayContract} as the fake and the JSON gateway. */
class HessianRepositoryGatewayConformanceTest extends RepositoryGatewayContract {

    private HessianConformanceHarness harness;
    private RepositoryGateway gateway;

    @BeforeEach
    void start() {
        harness = new HessianConformanceHarness();
        gateway = HessianGateways.repository(harness.client());
        // The contract's own two projects, shared over the wire under test — PROJECT_A carrying the ADR 0014
        // content type the contract pins, exactly as the JSON conformance fixture does.
        share(PROJECT_A, CONTENT_TYPE_A);
        share(PROJECT_B, null);
    }

    private void share(String projectId, String contentType) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("x"), "Thing"));
        harness.client().projects().share(projectId, project,
                new LogMessage(HessianConformanceHarness.USER, Instant.ofEpochSecond(1_000), "share"),
                null, contentType, null);
    }

    @AfterEach
    void stop() {
        if (harness != null) {
            harness.close();
        }
    }

    @Override
    protected RepositoryGateway gateway() {
        return gateway;
    }

    @Override
    protected SessionId session() {
        return harness.session();
    }

    @Override
    protected String principal() {
        return HessianConformanceHarness.USER; // the user that shared both contract projects
    }
}
