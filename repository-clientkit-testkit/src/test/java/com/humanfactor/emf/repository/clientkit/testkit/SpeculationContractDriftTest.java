package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.realtime.SpeculationChannel;
import com.humanfactor.emf.repository.clientkit.realtime.SpeculationTransport;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * <b>The self-test that gives {@link SpeculationTransportContract} its authority.</b> Four defects a plausible
 * speculation transport could have, each of which leaves the channel looking like it works: frames flow, peers see
 * edits, nothing throws.
 *
 * <p>Without this, "both bindings pass the contract" is a statement about the contract's <em>bindings</em> and not
 * about the contract. The presence contract learned that the hard way — it carried a reasoned exemption saying the
 * seam could not be conformed over, and the exemption was simply wrong.
 *
 * <p>The first two are the ones worth having. A transport that <b>keeps counting across an abandon</b> is the most
 * natural implementation there is — the counter is a field, and resetting it is an extra line somebody has to think
 * of — and its failure mode is the quietest in the whole channel: the peer's gap rule refuses the new stream, the
 * preview shows nothing, and no error exists anywhere. A transport that <b>fans out by connection</b> instead of by
 * username looks strictly more generous, and it puts two streams of one user onto one shadow, which is a permanent
 * gap rather than a richer preview.
 */
class SpeculationContractDriftTest {

    @Test
    void the_contract_catches_a_transport_that_keeps_counting_across_an_abandon() {
        assertThrows(AssertionError.class,
                () -> contractOver((user, t) -> new NeverRestarts(t)).a_stream_restarts_at_one_after_an_abandon(),
                "a resumed stream number is refused by every peer's gap rule, silently");
    }

    @Test
    void the_contract_catches_a_transport_that_fans_out_by_connection_rather_than_user() {
        assertThrows(AssertionError.class,
                () -> contractOver(new ByConnectionFanOut())
                        .a_users_own_second_editor_is_excluded_so_two_streams_cannot_share_one_name(),
                "two streams under one username interleave onto one shadow and never show anything");
    }

    @Test
    void the_contract_catches_a_close_that_does_not_abandon() {
        assertThrows(AssertionError.class,
                () -> contractOver((user, t) -> new CloseDoesNotAbandon(t))
                        .closing_a_channel_abandons_for_the_peers(),
                "a vanished editor leaves its preview standing on every other screen");
    }

    @Test
    void the_contract_catches_a_transport_that_sends_an_empty_frame_instead_of_refusing_it() {
        assertThrows(AssertionError.class,
                () -> contractOver((user, t) -> new AcceptsEmptyFrames(t)).an_empty_operation_list_is_refused(),
                "a numbered no-op is indistinguishable on the wire from a lost frame");
    }

    /**
     * The contract over an honest hub, with each transport wrapped by {@code defect}.
     *
     * <p>The defect receives the <b>username</b> as well as the transport, which is not decoration: the one defect
     * that needs it is the by-connection fan-out, and it needs it precisely because the mistake it models is about
     * identity. A first attempt at that defect echoed a user's frames back to the <em>sender's own</em> sink and
     * left the contract green — it was a different bug, affecting nobody, and it is the reason this file exists.
     */
    private static SpeculationTransportContract contractOver(
            BiFunction<String, SpeculationTransport, SpeculationTransport> defect) {
        InMemorySpeculationHub hub = new InMemorySpeculationHub();
        return new SpeculationTransportContract() {
            @Override
            protected SpeculationTransport transportFor(String username) {
                return defect.apply(username, hub.transportFor(username));
            }

            @Override
            protected Duration timeout() {
                return Duration.ofMillis(400); // these are meant to fail; do not wait the full five seconds
            }
        };
    }

    // ---- the injected defects ------------------------------------------------------------------------------------

    /** Base wrapper: delegates everything, so each defect below changes exactly one behaviour. */
    private abstract static class Wrapper implements SpeculationTransport {
        final SpeculationTransport delegate;

        Wrapper(SpeculationTransport delegate) {
            this.delegate = delegate;
        }
    }

    /**
     * Swallows the abandon so the delegate's counter keeps climbing.
     *
     * <p>Stands in for the far more common shape of the same bug — a transport that simply never resets its own
     * counter. Either way the next stream's first frame is not numbered 1.
     */
    private static final class NeverRestarts extends Wrapper {
        NeverRestarts(SpeculationTransport delegate) {
            super(delegate);
        }

        @Override
        public SpeculationChannel open(String projectId, Sink sink) {
            SpeculationChannel channel = delegate.open(projectId, sink);
            return new SpeculationChannel() {
                @Override public void speculate(List<AbstractOperation> ops) {
                    channel.speculate(ops);
                }
                @Override public void abandon() {
                    // the defect: the peers are told, but this channel's numbering carries on
                }
                @Override public void close() {
                    channel.close();
                }
            };
        }
    }

    /**
     * Excludes only the originating socket, so a user's <em>other</em> editor receives their stream.
     *
     * <p>The shared {@code sinksByUser} is what makes this the real mistake rather than a different one: the frame
     * has to reach a second channel opened under the same username, which is the state a by-connection fan-out
     * creates and a by-username one cannot.
     */
    private static final class ByConnectionFanOut
            implements BiFunction<String, SpeculationTransport, SpeculationTransport> {

        private final Map<String, List<SpeculationTransport.Sink>> sinksByUser = new ConcurrentHashMap<>();

        @Override
        public SpeculationTransport apply(String username, SpeculationTransport delegate) {
            return (projectId, sink) -> {
                List<SpeculationTransport.Sink> sameUser =
                        sinksByUser.computeIfAbsent(username, key -> new CopyOnWriteArrayList<>());
                sameUser.add(sink);
                SpeculationChannel channel = delegate.open(projectId, sink);
                return new SpeculationChannel() {
                    private long seq;

                    @Override public void speculate(List<AbstractOperation> ops) {
                        channel.speculate(ops);
                        seq++;
                        for (SpeculationTransport.Sink other : sameUser) {
                            if (other != sink) {
                                other.speculated(username, seq, ops); // the defect: same user, other socket
                            }
                        }
                    }
                    @Override public void abandon() {
                        channel.abandon();
                    }
                    @Override public void close() {
                        channel.close();
                    }
                };
            };
        }
    }

    /** Tears down locally without telling the peers, leaving a preview nobody owns. */
    private static final class CloseDoesNotAbandon extends Wrapper {
        CloseDoesNotAbandon(SpeculationTransport delegate) {
            super(delegate);
        }

        @Override
        public SpeculationChannel open(String projectId, Sink sink) {
            SpeculationChannel channel = delegate.open(projectId, sink);
            return new SpeculationChannel() {
                @Override public void speculate(List<AbstractOperation> ops) {
                    channel.speculate(ops);
                }
                @Override public void abandon() {
                    channel.abandon();
                }
                @Override public void close() {
                    // the defect: the peers are never told, so the preview stands
                }
            };
        }
    }

    /** Treats an empty operation list as a no-op send rather than refusing it. */
    private static final class AcceptsEmptyFrames extends Wrapper {
        AcceptsEmptyFrames(SpeculationTransport delegate) {
            super(delegate);
        }

        @Override
        public SpeculationChannel open(String projectId, Sink sink) {
            SpeculationChannel channel = delegate.open(projectId, sink);
            return new SpeculationChannel() {
                @Override public void speculate(List<AbstractOperation> ops) {
                    if (ops.isEmpty()) {
                        return; // the defect: silently accepted
                    }
                    channel.speculate(ops);
                }
                @Override public void abandon() {
                    channel.abandon();
                }
                @Override public void close() {
                    channel.close();
                }
            };
        }
    }
}
