package com.humanfactor.emf.repository.speculation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.transport.Json;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@link SpeculationWire} — the server's own parse/format of the speculation frames, and the boundary it keeps: the
 * envelope is read, the operations are relayed <b>uninterpreted</b> (offline-client spec §10.6).
 */
class SpeculationWireTest {

    @Test
    void a_speculate_frame_is_parsed_with_its_number() {
        SpeculationWire.ClientFrame frame =
                SpeculationWire.parseClient("{\"t\":\"speculate\",\"seq\":4,\"ops\":[{\"type\":\"attribute\"}]}");

        assertTrue(frame instanceof SpeculationWire.Speculate, "parsed as " + frame.getClass());
        assertEquals(4, ((SpeculationWire.Speculate) frame).seq());
    }

    @Test
    void an_abandon_frame_is_parsed() {
        assertTrue(SpeculationWire.parseClient("{\"t\":\"abandon\"}") instanceof SpeculationWire.Abandon);
    }

    /**
     * The payload goes out exactly as it came in — the server never maps it to an operation.
     *
     * <p>This is the assertion that keeps ADR 0001's module split true for this channel: the server has no dependency
     * on the operation taxonomy, so adding an operation kind is a client-side change. The round trip here is through
     * {@code Json} only, which is syntax and not semantics.
     */
    @Test
    void the_operations_payload_is_relayed_without_being_interpreted() {
        String inbound = "{\"t\":\"speculate\",\"seq\":1,"
                + "\"ops\":[{\"type\":\"attribute\",\"feature\":\"title\",\"new\":\"Dune\"}]}";
        SpeculationWire.Speculate parsed = (SpeculationWire.Speculate) SpeculationWire.parseClient(inbound);

        String outbound = SpeculationWire.speculated("ana", parsed.seq(), parsed.ops());

        Map<String, Object> m = Json.parseObject(outbound);
        assertEquals("speculated", m.get("t"));
        assertEquals("ana", m.get("origin"));
        assertEquals(1L, m.get("seq"));
        assertEquals(Json.parseObject(inbound).get("ops"), m.get("ops"),
                "the payload the peers receive is byte-for-byte the structure the sender sent");
    }

    @Test
    void an_abandoned_frame_is_formatted_with_its_origin() {
        assertEquals("abandoned", Json.parseObject(SpeculationWire.abandoned("bob")).get("t"));
        assertEquals("bob", Json.parseObject(SpeculationWire.abandoned("bob")).get("origin"));
    }

    /** A server→client frame arriving as if from a client is refused: directionality is a rule, not a convention. */
    @Test
    void a_server_shaped_frame_from_a_client_is_refused() {
        assertThrows(IllegalArgumentException.class, () -> SpeculationWire.parseClient(
                "{\"t\":\"speculated\",\"origin\":\"someone-else\",\"seq\":1,\"ops\":[]}"));
        assertThrows(IllegalArgumentException.class,
                () -> SpeculationWire.parseClient("{\"t\":\"abandoned\",\"origin\":\"someone-else\"}"));
    }

    /**
     * A client cannot name an origin, which is what stops an edit being attributed to another user.
     *
     * <p>The guard is structural rather than a filter: {@link SpeculationWire.Speculate} has no origin field at all,
     * so an {@code "origin"} in an inbound frame is parsed into nothing and the hub stamps the authenticated name.
     */
    @Test
    void an_origin_in_an_inbound_frame_is_ignored_and_the_server_stamps_its_own() {
        SpeculationWire.Speculate parsed = (SpeculationWire.Speculate) SpeculationWire.parseClient(
                "{\"t\":\"speculate\",\"seq\":1,\"origin\":\"victim\",\"ops\":[{\"type\":\"attribute\"}]}");

        assertEquals("ana", Json.parseObject(SpeculationWire.speculated("ana", parsed.seq(), parsed.ops()))
                .get("origin"));
    }

    @Test
    void a_frame_with_no_type_is_refused() {
        assertThrows(IllegalArgumentException.class, () -> SpeculationWire.parseClient("{\"seq\":1}"));
    }

    @Test
    void an_unknown_type_is_refused() {
        assertThrows(IllegalArgumentException.class, () -> SpeculationWire.parseClient("{\"t\":\"announce\"}"),
                "a presence frame on this socket is not a speculation frame");
    }

    @Test
    void a_missing_or_non_array_payload_is_refused_here_rather_than_at_every_peer() {
        assertThrows(IllegalArgumentException.class,
                () -> SpeculationWire.parseClient("{\"t\":\"speculate\",\"seq\":1}"));
        assertThrows(IllegalArgumentException.class,
                () -> SpeculationWire.parseClient("{\"t\":\"speculate\",\"seq\":1,\"ops\":\"Dune\"}"));
        assertThrows(IllegalArgumentException.class,
                () -> SpeculationWire.parseClient("{\"t\":\"speculate\",\"seq\":1,\"ops\":null}"));
    }

    @Test
    void a_fractional_sequence_number_is_refused_rather_than_truncated() {
        assertThrows(IllegalArgumentException.class,
                () -> SpeculationWire.parseClient("{\"t\":\"speculate\",\"seq\":2.5,\"ops\":[]}"));
    }

    @Test
    void a_missing_sequence_number_is_refused() {
        assertThrows(IllegalArgumentException.class,
                () -> SpeculationWire.parseClient("{\"t\":\"speculate\",\"ops\":[]}"));
    }

    /**
     * The server and the kit are independent implementations of one contract — the same split the presence and
     * version-event channels use, so a drift between the two sides shows up as a failure rather than being absorbed
     * by a shared helper.
     *
     * <p>Their agreement cannot be pinned here: {@code repository-server} does not depend on
     * {@code repository-clientkit}, which is the module split that makes the independence real in the first place.
     * {@code SpeculationOverJettyTest} in {@code repository-integration-tests} is where the two meet, over a socket
     * rather than in a method call — a stronger pin than this file could manage anyway.
     */
    @Test
    void the_wire_is_self_consistent_and_the_two_sided_contract_is_pinned_elsewhere() {
        String formatted = SpeculationWire.speculated("ana", 3, List.of(Map.of("type", "attribute")));

        Map<String, Object> m = Json.parseObject(formatted);
        assertEquals("speculated", m.get("t"));
        assertEquals(3L, m.get("seq"));
        assertTrue(m.get("ops") instanceof List<?>);
    }
}
