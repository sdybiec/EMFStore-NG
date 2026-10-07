package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;

/**
 * One frame of the speculation wire protocol — the channel that finally feeds {@link SpeculativeShadow}
 * (offline-client spec §10.6, ADR 0006 phase 5). A {@link SpeculationCodec} maps each frame to and from the JSON
 * text sent over the WebSocket.
 *
 * <h2>This channel carries content, and that is the whole point of it being a second channel</h2>
 * Every other push channel in Vellum pushes <b>pointers, never payloads</b>: a version event carries a
 * {@code VersionId} and a presence frame carries identity + a node id + a timestamp, and model content moves only over
 * the sealed, ACL-gated pull path. Speculation cannot obey that rule — an uncommitted operation <em>is</em> the
 * content, and there is nothing to pull because it was never committed.
 *
 * <p>So it is deliberately <b>not</b> carried on the presence socket, even though that socket already exists, is
 * READ-gated, re-authorizes on the heartbeat and is severed on revocation. Sharing it would mean that enabling
 * presence — "show me who else is here" — silently enables uncommitted-content fan-out, with no way to refuse the
 * second while keeping the first. A separate endpoint behind its own flag keeps that an operator's choice, and keeps
 * the presence channel's "not a content channel" rule literally true.
 *
 * <h2>Loss is not self-healing here, so every frame is numbered</h2>
 * A presence frame is an <em>absolute snapshot</em>: one that is dropped is replaced by the next, and a TTL heals the
 * rest. A speculative operation is an <em>increment</em>. Drop one and every later frame paints a preview that
 * silently diverges from what the peer is actually editing — a plausible, wrong picture, which is worse than no
 * picture. {@link Speculate#seq()} therefore numbers each frame of a stream from 1, the server passes the number
 * through without renumbering (renumbering would conceal a client-side gap), and a receiver that sees a gap
 * {@linkplain SpeculativeShadow#drop drops the shadow} rather than showing it. Failing closed is cheap: the preview
 * was never authoritative, and the peer's next commit replaces it anyway.
 *
 * <p>Directionality is by role, not enforced by the type: {@link Speculate} and {@link Abandon} flow client→server;
 * {@link Speculated} and {@link Abandoned} flow server→client. The server owns the username, so an origin never
 * appears on a client→server frame — it is stamped from the authenticated session, exactly as presence does it.
 */
public sealed interface SpeculationFrame
        permits SpeculationFrame.Speculate, SpeculationFrame.Abandon,
                SpeculationFrame.Speculated, SpeculationFrame.Abandoned {

    /**
     * client→server: "here are the next operations of my uncommitted edit." {@code seq} numbers the stream from 1; a
     * {@code seq} of 1 starts a fresh stream, which is how a peer that abandoned and began again is distinguished from
     * one continuing.
     */
    record Speculate(long seq, List<AbstractOperation> ops) implements SpeculationFrame {
        public Speculate {
            if (seq < 1) {
                throw new IllegalArgumentException("speculation seq must be >= 1: " + seq);
            }
            ops = List.copyOf(ops);
            if (ops.isEmpty()) {
                throw new IllegalArgumentException("a speculate frame must carry at least one operation");
            }
        }
    }

    /** client→server: "I abandoned the edit" — drop my preview with no trace. The channel stays open. */
    record Abandon() implements SpeculationFrame {}

    /** server→client: {@code origin}'s next speculative operations, with the stream number they were sent under. */
    record Speculated(String origin, long seq, List<AbstractOperation> ops) implements SpeculationFrame {
        public Speculated {
            if (origin == null || origin.isEmpty()) {
                throw new IllegalArgumentException("origin");
            }
            if (seq < 1) {
                throw new IllegalArgumentException("speculation seq must be >= 1: " + seq);
            }
            ops = List.copyOf(ops);
            if (ops.isEmpty()) {
                throw new IllegalArgumentException("a speculated frame must carry at least one operation");
            }
        }
    }

    /**
     * server→client: drop {@code origin}'s preview.
     *
     * <p>Sent when that peer abandons, when its socket closes (a crash must not leave a preview standing), and when
     * the server refuses one of its frames — see {@code SpeculationHub}'s payload cap. The last case is the reason
     * this frame is server-originated and not merely a relay of {@link Abandon}: a refused frame would otherwise
     * leave the receivers one gap behind with nothing to tell them, and a stale preview is the failure mode this
     * whole protocol is arranged to avoid.
     */
    record Abandoned(String origin) implements SpeculationFrame {
        public Abandoned {
            if (origin == null || origin.isEmpty()) {
                throw new IllegalArgumentException("origin");
            }
        }
    }
}
