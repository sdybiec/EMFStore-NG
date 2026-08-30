package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;

/**
 * {@link InMemorySyncGateway} against the seam contract. The scenarios differ only in what has been recorded
 * locally and what the server has committed, so each one is the smallest workspace that can be in that state.
 *
 * <p>{@code CONFLICTING} is the load-bearing fixture: both sides must edit the <em>same</em> attribute of the same
 * element, since that is what the fine-grained strategy grades as a hard conflict. Two edits to different
 * attributes of one element merge cleanly and would leave the conflict cases testing nothing.
 */
class InMemorySyncGatewayConformanceTest extends SyncGatewayContract {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");

    @Override
    protected SyncGateway gateway(Scenario scenario) {
        InMemorySyncGateway gateway = InMemorySyncGateway.over(book());
        return switch (scenario) {
            case CLEAN -> gateway;
            case DIRTY -> gateway.record(setTitle("orig", "local"));
            case STALE -> gateway.serverCommits(setTitle("orig", "remote"));
            // Different attributes: the local edit and the incoming edit do not contend.
            case DIRTY_AND_STALE -> gateway.record(setSubtitle(null, "local"))
                    .serverCommits(setTitle("orig", "remote"));
            // The same attribute on both sides — a hard conflict.
            case CONFLICTING -> gateway.record(setTitle("orig", "local"))
                    .serverCommits(setTitle("orig", "remote"));
        };
    }

    private static Project book() {
        InMemoryProject project = new InMemoryProject();
        ModelElement element = ModelElement.create(BOOK, "Book");
        element.setAttribute("title", "orig");
        project.addElement(element);
        return project;
    }

    private static AttributeOperation setTitle(Object from, Object to) {
        return new AttributeOperation(BOOK, "title", from, to);
    }

    private static AttributeOperation setSubtitle(Object from, Object to) {
        return new AttributeOperation(BOOK, "subtitle", from, to);
    }
}
