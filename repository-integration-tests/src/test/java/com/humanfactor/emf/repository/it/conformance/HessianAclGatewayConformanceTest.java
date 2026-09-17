package com.humanfactor.emf.repository.it.conformance;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.acl.AclGateway;
import com.humanfactor.emf.repository.clientkit.testkit.AclGatewayContract;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;

import java.time.Instant;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/**
 * The Hessian transport satisfies the same {@link AclGatewayContract} as the in-memory fake and the JSON gateway.
 *
 * <p>The contract is the point: until now the Hessian binding was verified by tests written for it, so it was
 * only ever as complete as what someone thought to check. Running the kit's own suite against it asks a
 * different question — does this transport satisfy the same specification the others do — and that is the
 * question a bespoke test cannot answer about itself.
 */
class HessianAclGatewayConformanceTest extends AclGatewayContract {

    private HessianConformanceHarness harness;
    private AclGateway gateway;

    @BeforeEach
    void start() {
        harness = new HessianConformanceHarness();
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("x"), "Thing"));
        harness.client().projects().share("P", project,
                new LogMessage(HessianConformanceHarness.USER, Instant.ofEpochSecond(1_000), "share"), null, null, null);
        gateway = HessianGateways.acl(harness.client());
    }

    @AfterEach
    void stop() {
        if (harness != null) {
            harness.close();
        }
    }

    @Override
    protected AclGateway gateway() {
        return gateway;
    }

    @Override
    protected String projectId() {
        return "P";
    }
}
