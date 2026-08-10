package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.acl.AclGateway;

/** The in-memory {@link AclGateway} fake satisfies the shared {@link AclGatewayContract}. */
class InMemoryAclGatewayConformanceTest extends AclGatewayContract {

    private final InMemoryAclGateway gateway = new InMemoryAclGateway();

    @Override
    protected AclGateway gateway() {
        return gateway;
    }

    @Override
    protected String projectId() {
        return "P";
    }
}
