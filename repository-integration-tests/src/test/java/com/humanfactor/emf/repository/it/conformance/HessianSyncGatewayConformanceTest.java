package com.humanfactor.emf.repository.it.conformance;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.clientkit.testkit.SyncGatewayContract;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.Branch;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/**
 * The sync protocol itself — commit, update, preview, conflict classification — over the Hessian wire, against
 * the same 20-case {@link SyncGatewayContract} the JSON transport satisfies.
 *
 * <p>This is the suite worth having. The other three contracts check request/response calls that are hard to get
 * subtly wrong; this one drives a {@code SynchronizationController} through five fixture states (clean, dirty,
 * stale, dirty-and-stale, conflicting) and checks what the client concludes about each. Those conclusions depend
 * on operations and version topology surviving the wire intact, which is exactly what a binary codec can get
 * wrong in ways a smoke test never notices.
 *
 * <p>It could not be written until {@code ControllerSyncGateway} stopped naming {@code RepositoryHttpClient} in
 * its constructor. The class was already transport-agnostic in substance — every call but one goes through the
 * controller, which takes any {@code RepositoryEndpoint} — so a single {@code client.history(...)} was the whole
 * reason twenty cases of protocol coverage applied to one transport.
 *
 * <p>Each scenario is built the way it actually arises, mirroring the JSON fixture: a second client, checked out
 * from the same share, commits ahead of the one under test. {@code CONFLICTING} has both editing the
 * <em>same</em> attribute of the same element; {@code DIRTY_AND_STALE} has them editing different ones.
 */
class HessianSyncGatewayConformanceTest extends SyncGatewayContract {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final LogMessage LOG =
            new LogMessage(HessianConformanceHarness.USER, Instant.ofEpochSecond(1_700), "edit");

    private HessianConformanceHarness harness;

    @BeforeEach
    void start() {
        harness = new HessianConformanceHarness();
        InMemoryProject initial = new InMemoryProject();
        ModelElement element = ModelElement.create(X, "Thing");
        element.setAttribute("title", "orig");
        initial.addElement(element);
        harness.client().projects().share("P", initial, LOG, null, null, null);
    }

    @AfterEach
    void stop() {
        if (harness != null) {
            harness.close();
        }
    }

    @Override
    protected SyncGateway gateway(Scenario scenario) {
        CheckoutResult checkout = harness.client().checkout("P", Branch.DEFAULT);
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());

        switch (scenario) {
            case CLEAN -> { }
            case DIRTY -> space.record(title("local"));
            case STALE -> otherClientCommits(title("remote"));
            case DIRTY_AND_STALE -> {
                space.record(subtitle("local"));       // a different attribute: no contention
                otherClientCommits(title("remote"));
            }
            case CONFLICTING -> {
                space.record(title("local"));          // the same attribute: a hard conflict
                otherClientCommits(title("remote"));
            }
        }
        // The sync surface for the controller, the management route for the history topology the preview needs.
        return new ControllerSyncGateway(harness.client().sync(), space,
                (projectId, branch) -> harness.client().projects().history(projectId, branch));
    }

    /** A second client, over the same wire, moving the head ahead of the one under test. */
    private void otherClientCommits(AbstractOperation edit) {
        CheckoutResult theirs = harness.client().checkout("P", Branch.DEFAULT);
        harness.client().sync().commit("P", Branch.DEFAULT, theirs.version(),
                new ChangePackage(List.of(edit), LOG), LOG, null);
    }

    private static AbstractOperation title(String value) {
        return new AttributeOperation(X, "title", "orig", value);
    }

    private static AbstractOperation subtitle(String value) {
        return new AttributeOperation(X, "subtitle", null, value);
    }
}
