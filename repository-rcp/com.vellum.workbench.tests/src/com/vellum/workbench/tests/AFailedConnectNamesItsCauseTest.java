package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;

import com.vellum.workbench.ui.logging.FailureText;
import java.io.IOException;
import java.net.ConnectException;
import org.junit.Test;

/**
 * <b>A failed connect says why</b>, in the dialog a person reads.
 *
 * <p>The Connect dialog used to show only the outermost message, so a refused connection read
 * <i>"transport failure calling http://localhost:50498"</i> and nothing more, with the cause logged nowhere. The
 * shape below is the one {@code RepositoryHttpClient} throws: a transport wrapper around the JDK's
 * {@code ConnectException}, which carries no message of its own. That case is why the cause's type, not only its
 * message, has to reach the reader.
 */
public final class AFailedConnectNamesItsCauseTest {

    @Test
    public void aRefusedConnectionIsNamedEvenThoughTheJdkGivesItNoMessage() {
        RuntimeException failed = new IllegalStateException("transport failure calling http://localhost:50498",
                new ConnectException());

        assertEquals("transport failure calling http://localhost:50498\ncaused by ConnectException",
                FailureText.withCauses(failed));
    }

    @Test
    public void everyCauseIsListedOutermostFirstWithItsMessage() {
        RuntimeException failed = new IllegalStateException("outer",
                new IOException("middle", new ConnectException("Connection refused")));

        assertEquals("outer\ncaused by IOException: middle\ncaused by ConnectException: Connection refused",
                FailureText.withCauses(failed));
    }

    @Test
    public void aCyclicCauseChainIsWalkedOnce() {
        IOException first = new IOException("first");
        IOException second = new IOException("second", first);
        first.initCause(second);

        assertEquals("first\ncaused by IOException: second", FailureText.withCauses(first));
    }
}
