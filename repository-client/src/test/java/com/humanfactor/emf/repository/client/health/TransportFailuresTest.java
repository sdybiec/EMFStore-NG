package com.humanfactor.emf.repository.client.health;

import com.humanfactor.emf.repository.transport.TransportException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The one definition of "did the server answer?", and the distinction it exists to keep.
 *
 * <p>The rule is short enough to look obvious and is not: <b>a server that refuses you is not a server you cannot
 * reach.</b> Getting it backwards tells a user their work is unsent at the moment the server has just replied to
 * them, which is the worst available answer — it is wrong, and it is wrong in the direction that causes someone to
 * start recovering work that was never at risk.
 */
class TransportFailuresTest {

    @Test
    void aRefusalIsNotAnAbsence() {
        // 403, 409, 423: the round trip completed and the answer was no.
        assertFalse(TransportFailures.isUnreachable(new IllegalStateException("locked by another user")));
        assertFalse(TransportFailures.isUnreachable(new SecurityException("forbidden")));
    }

    @Test
    void aTransportFailureIsAnAbsence() {
        assertTrue(TransportFailures.isUnreachable(new TransportException("connection refused")));
        assertTrue(TransportFailures.isUnreachable(new SocketTimeoutException("read timed out")));
    }

    @Test
    void aWrappedTransportFailureIsStillAnAbsence() {
        // The case that makes the cause walk necessary rather than fastidious: every layer that catches a
        // transport failure wraps it, and classifying only the outermost type would call a wrapped
        // connection-refused a domain error.
        assertTrue(TransportFailures.isUnreachable(
                new IllegalStateException("update failed", new TransportException("connection reset"))));
        assertTrue(TransportFailures.isUnreachable(
                new RuntimeException("outer", new IllegalStateException("middle", new IOException("inner")))));
    }

    @Test
    void aSelfReferentialCauseChainTerminates() {
        // A diagnostic that hangs is worse than one that is wrong. Contrived, and cheap to be certain about.
        Exception loop = new Exception("round and round") {
            @Override
            public synchronized Throwable getCause() {
                return this;
            }
        };
        assertFalse(TransportFailures.isUnreachable(loop));
    }

    @Test
    void nothingIsNotAnAbsence() {
        assertFalse(TransportFailures.isUnreachable(null));
    }
}
