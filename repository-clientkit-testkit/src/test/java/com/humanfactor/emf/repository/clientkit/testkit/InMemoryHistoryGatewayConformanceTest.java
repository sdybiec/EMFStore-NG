package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.history.HistoryGateway;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;

/** The in-memory {@link HistoryGateway} fake satisfies the shared {@link HistoryGatewayContract}. */
class InMemoryHistoryGatewayConformanceTest extends HistoryGatewayContract {

    private final InMemoryHistoryGateway gateway = new InMemoryHistoryGateway()
            .version("1", null, "alice", "share")
            .version("2", "1", "alice", "edit",
                    new AttributeOperation(ModelElementId.fromString("x"), "name", null, "n1"))
            .tag("2", "v1.0");

    @Override
    protected HistoryGateway gateway() {
        return gateway;
    }

    @Override
    protected String projectId() {
        return "P";
    }

    @Override
    protected String headTag() {
        return "v1.0";
    }
}
