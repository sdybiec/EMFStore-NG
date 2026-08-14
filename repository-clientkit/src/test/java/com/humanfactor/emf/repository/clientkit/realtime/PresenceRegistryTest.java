package com.humanfactor.emf.repository.clientkit.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.model.ModelElementId;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** The presence model (spec §10.5): live per-project awareness with TTL expiry and change notification. */
class PresenceRegistryTest {

    private final AtomicLong now = new AtomicLong(0);

    private PresenceRegistry registry(long ttlMillis) {
        return new PresenceRegistry(Duration.ofMillis(ttlMillis), now::get);
    }

    private static Presence presence(String user) {
        return new Presence(user, ModelElementId.fromString("node-" + user), Instant.EPOCH);
    }

    @Test
    void announcedPeersAreListedSortedByUsername() {
        PresenceRegistry registry = registry(1_000);
        registry.announce("P", presence("bob"));
        registry.announce("P", presence("ana"));

        assertEquals(List.of("ana", "bob"),
                registry.presentIn("P").stream().map(Presence::username).toList());
        assertTrue(registry.presentIn("OTHER").isEmpty(), "a project no one is in has no presence");
    }

    @Test
    void reAnnouncingRefreshesTheSamePeerNotDuplicates() {
        PresenceRegistry registry = registry(1_000);
        registry.announce("P", presence("ana"));
        now.set(500);
        registry.announce("P", new Presence("ana", ModelElementId.fromString("moved"), Instant.EPOCH));

        List<Presence> present = registry.presentIn("P");
        assertEquals(1, present.size());
        assertEquals("moved", present.get(0).structureNode().value());
    }

    @Test
    void aPeerExpiresAfterTheTtlWithoutReAnnouncing() {
        PresenceRegistry registry = registry(1_000);
        registry.announce("P", presence("ana"));
        assertEquals(1, registry.presentIn("P").size());

        now.set(1_000); // reached the TTL
        assertTrue(registry.presentIn("P").isEmpty(), "a peer that stopped announcing fades out");
    }

    @Test
    void reAnnouncingKeepsAPeerAliveAcrossTheTtl() {
        PresenceRegistry registry = registry(1_000);
        registry.announce("P", presence("ana"));
        now.set(900);
        registry.announce("P", presence("ana")); // heartbeat before expiry
        now.set(1_800); // 900ms since the last announce — still within TTL
        assertEquals(1, registry.presentIn("P").size());
    }

    @Test
    void withdrawDropsAPeerImmediately() {
        PresenceRegistry registry = registry(10_000);
        registry.announce("P", presence("ana"));
        registry.withdraw("P", "ana");
        assertTrue(registry.presentIn("P").isEmpty());
    }

    @Test
    void listenersGetTheFreshViewOnChange() {
        PresenceRegistry registry = registry(10_000);
        List<List<String>> views = new ArrayList<>();
        registry.addListener((projectId, present) -> views.add(present.stream().map(Presence::username).toList()));

        registry.announce("P", presence("ana"));
        registry.announce("P", presence("bob"));
        registry.withdraw("P", "ana");

        assertEquals(List.of(List.of("ana"), List.of("ana", "bob"), List.of("bob")), views);
    }

    @Test
    void aClosedListenerStopsReceiving() throws Exception {
        PresenceRegistry registry = registry(10_000);
        List<String> fired = new ArrayList<>();
        AutoCloseable handle = registry.addListener((projectId, present) -> fired.add(projectId));
        registry.announce("P", presence("ana"));
        handle.close();
        registry.announce("P", presence("bob"));
        assertEquals(List.of("P"), fired);
    }

    @Test
    void aTransportFanoutMakesTwoRegistriesSeeEachOther() {
        // A minimal in-JVM stand-in for the future WebSocket transport: announce fans out to every joined registry.
        List<PresenceRegistry> hub = new ArrayList<>();
        PresenceRegistry ana = registry(10_000);
        PresenceRegistry bob = registry(10_000);
        hub.add(ana);
        hub.add(bob);

        Presence anaHere = presence("ana");
        hub.forEach(member -> member.announce("P", anaHere)); // ana announces; the transport relays to all

        assertEquals(List.of("ana"), bob.presentIn("P").stream().map(Presence::username).toList());
        assertEquals(List.of("ana"), ana.presentIn("P").stream().map(Presence::username).toList());
    }

    @Test
    void peersAtReturnsOnlyThoseAtTheGivenNode() {
        PresenceRegistry registry = registry(10_000);
        ModelElementId chapter = ModelElementId.fromString("chapter-1");
        ModelElementId preface = ModelElementId.fromString("preface");
        registry.announce("P", new Presence("ana", chapter, Instant.EPOCH));
        registry.announce("P", new Presence("bob", chapter, Instant.EPOCH));
        registry.announce("P", new Presence("cid", preface, Instant.EPOCH));

        // Sorted by username, filtered to the node — ana and bob are on chapter-1, cid is elsewhere.
        assertEquals(List.of("ana", "bob"),
                registry.peersAt("P", chapter).stream().map(Presence::username).toList());
        assertEquals(List.of("cid"),
                registry.peersAt("P", preface).stream().map(Presence::username).toList());
        assertTrue(registry.peersAt("P", ModelElementId.fromString("empty")).isEmpty(),
                "a node no one is at has no peers");
        assertTrue(registry.peersAt("OTHER", chapter).isEmpty(), "a project no one is in has no peers at any node");
    }

    @Test
    void peersAtExpiresWithTheProjectView() {
        PresenceRegistry registry = registry(1_000);
        ModelElementId node = ModelElementId.fromString("n");
        registry.announce("P", new Presence("ana", node, Instant.EPOCH));
        assertEquals(1, registry.peersAt("P", node).size());

        now.set(1_000); // TTL elapsed with no re-announce
        assertTrue(registry.peersAt("P", node).isEmpty(), "an expired peer is not reported at its node");
    }
}
