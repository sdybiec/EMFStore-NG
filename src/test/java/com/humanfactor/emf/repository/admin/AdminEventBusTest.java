package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.admin.event.AdminEvent;
import com.humanfactor.emf.repository.admin.event.AdminEventBus;
import com.humanfactor.emf.repository.admin.event.InMemoryAdminEventBus;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit coverage for {@link InMemoryAdminEventBus} (design note admin-operator-ui, real-time push): delivery to
 * subscribers, unsubscribe, and isolation of a throwing subscriber.
 */
class AdminEventBusTest {

    @Test
    void deliversToSubscribersUntilUnsubscribed() {
        InMemoryAdminEventBus bus = new InMemoryAdminEventBus();
        List<AdminEvent> got = new ArrayList<>();
        AdminEventBus.Subscription sub = bus.subscribe(got::add);
        assertEquals(1, bus.subscriberCount());

        bus.publish(new AdminEvent("node", "drain", "<node>"));
        assertEquals(1, got.size());
        assertEquals("drain", got.get(0).action());

        sub.close();
        assertEquals(0, bus.subscriberCount());
        bus.publish(new AdminEvent("tenant", "suspend", "acme"));
        assertEquals(1, got.size(), "no delivery after unsubscribe");
    }

    @Test
    void aThrowingSubscriberDoesNotBlockOthers() {
        InMemoryAdminEventBus bus = new InMemoryAdminEventBus();
        List<AdminEvent> got = new ArrayList<>();
        bus.subscribe(e -> { throw new RuntimeException("boom"); });
        bus.subscribe(got::add);

        bus.publish(new AdminEvent("job", "cancel", "j1")); // must not propagate the first subscriber's failure
        assertEquals(1, got.size());
        assertTrue(got.get(0).target().equals("j1"));
    }
}
