package com.humanfactor.emf.repository.transport.hessian;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.protocol.LoadShedder;
import com.humanfactor.emf.repository.server.snapshot.SnapshotSource;
import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.EndpointResolver;
import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient;
import com.humanfactor.emf.repository.transport.hessian.client.SnapshotStreamClient;
import com.humanfactor.emf.repository.transport.hessian.server.JettyHessianServer;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The two load controls that reach this port through {@code EmbeddedServerPolicy}: the admission ceiling and the
 * drain window.
 *
 * <h2>Why these were missing, and why that is the interesting part</h2>
 * An earlier pass closed the drain <em>gate</em> and the rate limit on this port, because those were the two
 * controls it was asked about. Three more had the same shape and were not looked at:
 * {@code vellum.request.timeout}, {@code vellum.drain.timeout} and {@code vellum.admission.max-concurrent} were
 * each a documented, runtime-tunable key the launcher applied to two of the node's three ports.
 * <b>Fixing the controls someone points at is not the same as fixing the category they belong to</b>, and
 * nothing in the codebase asked the categorical question until the ports were compared knob by knob.
 *
 * <p>These two are tested here rather than against a launched node because both need a request to still be in
 * flight while something else happens, and a blocking endpoint is not something a launched node will hand you.
 * A latch makes that exact and free of timing luck; racing two real calls and hoping they overlap would be a
 * flake wearing a test's clothes. The launcher's half — that it populates this policy at all rather than passing
 * {@code none()} — is observed at the node in {@code HessianPortEdgeControlsTest}, through the third control,
 * since all three arrive from one construction site.
 */
class HessianLoadControlsTest {

    /** An endpoint whose {@code headOf} blocks until released, so a request can be held in flight on purpose. */
    private static final class BlockingEndpoint implements RepositoryEndpoint {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        @Override
        public VersionId headOf(String projectId, String branch) {
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return VersionId.of("v1");
        }

        @Override
        public Version commit(String p, String b, VersionId base, ChangePackage cp, LogMessage log, String owner) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
            return List.of();
        }

        @Override
        public LockToken acquireLock(String projectId, String owner) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void releaseLock(String projectId, LockToken token) {
        }
    }

    /**
     * A second caller is shed while the ceiling is full, and admitted again once the slot comes back.
     *
     * <p>The second half is the control, and it is what distinguishes a working ceiling from a broken port: a
     * refusal that never lifts is not admission control, it is an outage. It also proves the slot is released —
     * a {@code tryAcquire} without its {@code finally} leaks one permit per request and ratchets the node to
     * zero, which is the failure mode a ceiling is supposed to prevent rather than cause.
     */
    @Test
    void aSecondCallerIsShedWhileTheCeilingIsFullAndAdmittedAfterwards() throws Exception {
        BlockingEndpoint endpoint = new BlockingEndpoint();
        EmbeddedServerPolicy policy =
                new EmbeddedServerPolicy(null, new LoadShedder(1), null, 0);
        JettyHessianServer server =
                new JettyHessianServer(EndpointResolver.fixed(endpoint), policy, 0).start();
        try {
            URI rpc = URI.create("http://localhost:" + server.port() + HessianPaths.RPC_PATH);

            AtomicReference<Object> firstResult = new AtomicReference<>();
            Thread holder = new Thread(() -> firstResult.set(new HessianRpcClient(rpc).headOf("p", "trunk")));
            holder.start();
            assertTrue(endpoint.entered.await(10, TimeUnit.SECONDS),
                    "the first call never reached the endpoint, so nothing was holding the slot");

            RuntimeException shed = assertThrows(RuntimeException.class,
                    () -> new HessianRpcClient(rpc).headOf("p", "trunk"),
                    "a second call was served while the node's only in-flight slot was taken");
            assertTrue(String.valueOf(shed.getMessage()).contains("503"),
                    "shedding must say 503, the answer the JSON port gives, not some port-specific dialect: "
                            + shed.getMessage());

            endpoint.release.countDown();
            holder.join(10_000);
            assertEquals(VersionId.of("v1"), firstResult.get(), "the held call did not complete");

            assertNotNull(new HessianRpcClient(rpc).headOf("p", "trunk"),
                    "the port is still refusing after the slot was freed, so the permit leaked and the ceiling "
                            + "ratchets down rather than recovering");
        } finally {
            endpoint.release.countDown();
            server.stop();
        }
    }

    /**
     * A snapshot source whose {@code checkout} blocks, so a <em>stream</em> can be held in flight on purpose.
     *
     * <p>A second class rather than another interface on {@link BlockingEndpoint}: {@code EndpointResolver.fixed}
     * hands one object to every mount, so widening that one would quietly change what the RPC cases above are
     * running against.
     */
    private static final class BlockingSnapshots implements RepositoryEndpoint, SnapshotSource {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        @Override
        public CheckoutResult checkout(String projectId, String branch) {
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            InMemoryProject project = new InMemoryProject();
            project.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
            return new CheckoutResult(project, VersionId.of("v1"), branch);
        }

        @Override
        public CheckoutResult checkoutVersion(String projectId, VersionId version) {
            throw new UnsupportedOperationException();
        }

        @Override
        public VersionId headOf(String projectId, String branch) {
            return VersionId.of("v1");
        }

        @Override
        public Version commit(String p, String b, VersionId base, ChangePackage cp, LogMessage log, String owner) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
            return List.of();
        }

        @Override
        public LockToken acquireLock(String projectId, String owner) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void releaseLock(String projectId, LockToken token) {
        }
    }

    /**
     * The checkout route observes the same ceiling, and gives the slot back.
     *
     * <p>Its own case rather than an inference from the RPC one, because the ceiling is not enforced in one place:
     * each servlet gates itself, so "the port sheds" is two independent claims wearing one name. And this is the
     * route where the claim matters most — a checkout holds its slot for as long as it streams a whole project,
     * where an RPC call holds one for a round trip, so if either route were going to be quietly exempted to keep
     * bulk transfers flowing it would be this one.
     *
     * <p>The recovery half is the same control as above and carries the same weight: a slot held for the length of
     * a stream is a slot with much more opportunity to leak, and a ceiling that ratchets to zero is an outage the
     * admission control caused rather than prevented.
     */
    @Test
    void aSecondCheckoutIsShedWhileTheCeilingIsFullAndAdmittedAfterwards() throws Exception {
        BlockingSnapshots endpoint = new BlockingSnapshots();
        EmbeddedServerPolicy policy =
                new EmbeddedServerPolicy(null, new LoadShedder(1), null, 0);
        JettyHessianServer server =
                new JettyHessianServer(EndpointResolver.fixed(endpoint), policy, 0).start();
        try {
            URI stream = URI.create("http://localhost:" + server.port() + HessianPaths.CHECKOUT_PATH);

            AtomicReference<CheckoutResult> firstResult = new AtomicReference<>();
            Thread holder = new Thread(() ->
                    firstResult.set(new SnapshotStreamClient(stream).checkout("p", "trunk")));
            holder.start();
            assertTrue(endpoint.entered.await(10, TimeUnit.SECONDS),
                    "the first checkout never reached the source, so nothing was holding the slot");

            TransportException shed = assertThrows(TransportException.class,
                    () -> new SnapshotStreamClient(stream).checkout("p", "trunk"),
                    "a second checkout was served while the node's only in-flight slot was taken");
            assertTrue(shed.getMessage().contains("503"),
                    "shedding must say 503 on this route too, the answer the RPC route and the JSON port both "
                            + "give: " + shed.getMessage());

            endpoint.release.countDown();
            holder.join(10_000);
            assertEquals(VersionId.of("v1"), firstResult.get().version(), "the held checkout did not complete");

            assertNotNull(new SnapshotStreamClient(stream).checkout("p", "trunk").version(),
                    "the checkout route is still refusing after the slot was freed, so the permit leaked and the "
                            + "ceiling ratchets down rather than recovering");
        } finally {
            endpoint.release.countDown();
            server.stop();
        }
    }

    /**
     * A stop with a drain window waits for the call already in flight.
     *
     * <p>This port is stopped <b>first</b> on shutdown, before the JSON ports drain — right, because the RPC
     * surface should stop accepting earliest, and all the more reason it should not sever what it already
     * accepted. With no stop timeout Jetty tears the connector down under the request.
     */
    @Test
    void aStopWithADrainWindowWaitsForTheCallInFlight() throws Exception {
        BlockingEndpoint endpoint = new BlockingEndpoint();
        EmbeddedServerPolicy policy = new EmbeddedServerPolicy(null, null, null, 5);
        JettyHessianServer server =
                new JettyHessianServer(EndpointResolver.fixed(endpoint), policy, 0).start();

        URI rpc = URI.create("http://localhost:" + server.port() + HessianPaths.RPC_PATH);
        AtomicReference<Object> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread caller = new Thread(() -> {
            try {
                result.set(new HessianRpcClient(rpc).headOf("p", "trunk"));
            } catch (Throwable t) {
                failure.set(t);
            }
        });
        caller.start();
        assertTrue(endpoint.entered.await(10, TimeUnit.SECONDS), "the call never reached the endpoint");

        // Let the work finish just after the stop begins, so the stop has something to wait for.
        Thread releaser = new Thread(() -> {
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            endpoint.release.countDown();
        });
        releaser.start();
        server.stop();
        caller.join(10_000);
        releaser.join(10_000);

        assertEquals(VersionId.of("v1"), result.get(),
                "the in-flight call did not complete across the stop — it was severed rather than drained"
                        + (failure.get() == null ? "" : ", failing with " + failure.get()));
    }

    /** A policy built the old way still compiles and still means "no edge controls". */
    @Test
    void theSingleArgumentPolicyStillMeansUnmetered() {
        EmbeddedServerPolicy legacy = new EmbeddedServerPolicy(null);
        assertTrue(legacy.admits("anyone"));
        assertTrue(legacy.admitInFlight(), "a policy with no shedder must admit unconditionally");
        legacy.releaseSlot(); // must not throw when there is nothing to release
        assertEquals(0, legacy.drainTimeoutSeconds());
    }
}
