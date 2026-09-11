package com.humanfactor.emf.repository.server.persistence;

import java.util.Map;

/**
 * The {@link StorageDurability} provider for engines that are already durable against power loss, so
 * {@code vellum.db.force-writes=true} is satisfied by doing nothing and saying so.
 *
 * <h2>Why this ships in the server, unlike the H2 provider</h2>
 * It needs <b>no driver</b>. Answering "PostgreSQL fsyncs WAL before it acknowledges" is a statement about an
 * engine, not a dependency on one — there is nothing to compile against and nothing to install. So it lives
 * here and is always on the classpath, which matters: the failure it fixes was a node refusing to boot, and a
 * fix for that which itself has to be added to the classpath would leave the same trap one step further along.
 *
 * <p>Contrast {@code repository-h2}, which must be a separate module precisely because its remedy <em>does</em>
 * require compiling against H2.
 *
 * <h2>What the claim means, and what it does not</h2>
 * Each entry asserts that the engine, <b>in its default configuration</b>, does not acknowledge a write it
 * could lose to a power cut. It is not a measurement of the running server, and nothing reachable from a JDBC
 * URL could make it one — a PostgreSQL instance with {@code synchronous_commit = off} is not power-loss durable
 * and looks identical from here.
 *
 * <p>That is why the answer carries a reason rather than a boolean: the operator reads what was assumed on
 * their behalf. <b>A durability claim that does not say what it is assuming is indistinguishable from one that
 * checked</b>, and this one assumed.
 *
 * <h2>Adding an engine</h2>
 * Only for engines whose <em>default</em> acknowledges after a durable write. An engine that merely
 * <em>can</em> be configured durably belongs nowhere in this map: claiming it would assure a deployment that
 * had not been configured that way, which is the silent no-op the whole seam is arranged against.
 */
public final class AlreadyDurableEngines implements StorageDurability {

    /** JDBC URL prefix → why that engine needs nothing from Vellum. */
    private static final Map<String, String> DURABLE_BY_DEFAULT = Map.of(
            "jdbc:postgresql:",
            "PostgreSQL's default synchronous_commit=on flushes the write-ahead log before acknowledging a "
                    + "commit, so forced writes add nothing. If this server runs with synchronous_commit=off "
                    + "that is no longer true, and Vellum cannot see it from here.");

    @Override
    public Assurance assure(String jdbcUrl) {
        if (jdbcUrl == null) {
            return new Assurance.NotMine();
        }
        for (Map.Entry<String, String> engine : DURABLE_BY_DEFAULT.entrySet()) {
            if (jdbcUrl.startsWith(engine.getKey())) {
                return new Assurance.AlreadyDurable(engine.getValue());
            }
        }
        return new Assurance.NotMine();
    }

    @Override
    public String toString() {
        return "AlreadyDurableEngines" + DURABLE_BY_DEFAULT.keySet();
    }
}
