package com.humanfactor.emf.repository.client.health;

import com.humanfactor.emf.repository.transport.TransportException;

import java.io.IOException;

/**
 * The one definition of <b>did the server answer?</b>
 *
 * <h2>Why this is one place and not two</h2>
 * Two things in this tree answer that question and they answered it separately. {@code RepositoryHttpClient} knows
 * structurally — it is the code that either completed a round trip or did not — and reports
 * {@link ClientHealth#exchangeAnswered()} or {@link ClientHealth#exchangeFailed()} accordingly.
 * {@code ConnectivityMonitor} had to <em>infer</em> it from a caught {@link Throwable}, because the workbench hands
 * it exceptions rather than outcomes, and carried its own cause-chain walk to do so.
 *
 * <p>Both were right and they were one rule written twice. The rule is not obvious enough to be safe as folklore:
 * <b>a server that refuses you is not a server you cannot reach.</b> A 403, a 409, a 423 all mean the round trip
 * completed and the answer was no — and reporting that as offline tells a user their work is unsent when the
 * server had just replied to them. Only a transport failure, where no answer arrived at all, means unreachable.
 *
 * <h2>Where it lives</h2>
 * In {@code repository-client}, because {@code repository-clientkit} depends on it and not the other way round —
 * the shared definition has to sit under both users, and the transport whose exceptions it classifies is here.
 *
 * <h2>Named for what it classifies, not for what it is about</h2>
 * The first name here was {@code Reachability}, which collided with {@code ConnectivityMonitor.Reachability} — an
 * interface that <em>probes</em>. The compiler found it; the clash was worth more than the inconvenience, because
 * the two are genuinely different ideas sharing a topic. One asks the server whether it is there. This one reads a
 * failure that has already happened and says whether an answer arrived. A single name for both would have been
 * wrong even where it compiled.
 *
 * <h2>What it is not</h2>
 * Not a state, and not a probe. It classifies one failure. Whether the client is <em>currently</em> reachable is
 * {@link ClientHealth}'s business, from the outcomes it is told about; whether the server is reachable <em>right
 * now</em> when nothing has been tried is a question only an active probe can answer, and neither this nor
 * {@code ClientHealth} attempts it.
 */
public final class TransportFailures {

    private TransportFailures() {
    }

    /**
     * Whether {@code failure} means the round trip never completed.
     *
     * <p>Walks the cause chain, because a transport failure is routinely wrapped by the layer that caught it —
     * classifying only the outermost type would call a wrapped connection-refused a domain error and report a
     * disconnected client as merely refused.
     *
     * @param failure the caught exception, or null
     * @return true when no answer arrived; false when the server answered, including when it answered "no"
     */
    public static boolean isUnreachable(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof TransportException || cause instanceof IOException) {
                return true; // connection refused/reset, DNS failure, read/connect timeout, …
            }
            if (cause.getCause() == cause) {
                break; // a self-referential cause chain would otherwise spin here forever
            }
        }
        return false;
    }
}
