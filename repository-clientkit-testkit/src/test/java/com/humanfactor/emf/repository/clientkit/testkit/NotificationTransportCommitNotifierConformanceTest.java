package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.realtime.NotificationTransportCommitNotifier;
import com.humanfactor.emf.repository.clientkit.realtime.RemoteCommitNotifier;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.HashMap;
import java.util.Map;

/**
 * {@link NotificationTransportCommitNotifier} against the shared contract — the binding a co-located server (the
 * bundled Local Vellum, in-process) is watched through.
 *
 * <p>This is the binding whose close is the interesting one. The SDK {@code NotificationTransport} has no
 * unsubscribe, so {@code watch} wraps the caller's consumer in a flag and {@code close()} flips it: the subscription
 * stays on the bus forever and the wrapper stops passing events on. That satisfies the seam's guarantee from the
 * caller's side, which is what the guarantee is about, and it is exactly the arrangement a shared flag rather than a
 * per-watch one would break — see {@code closingTheHandleStopsDelivery}, whose witness watch is still open.
 *
 * <p>The transport runs in {@link InMemoryNotificationTransport#direct() direct} mode so publication and delivery
 * are one call. The contract's awaits are then trivially satisfied here and do the real work over SSE.
 */
class NotificationTransportCommitNotifierConformanceTest extends RemoteCommitNotifierContract {

    private final InMemoryNotificationTransport bus = InMemoryNotificationTransport.direct();
    private final RemoteCommitNotifier notifier = new NotificationTransportCommitNotifier(bus);
    private final Map<String, Integer> advanced = new HashMap<>();

    @Override
    protected RemoteCommitNotifier notifier() {
        return notifier;
    }

    @Override
    protected VersionId commitTo(String projectId) {
        VersionId version = VersionId.of(projectId + "-v" + advanced.merge(projectId, 1, Integer::sum));
        bus.publish(new VersionEvent(projectId, Branch.DEFAULT, version));
        return version;
    }
}
