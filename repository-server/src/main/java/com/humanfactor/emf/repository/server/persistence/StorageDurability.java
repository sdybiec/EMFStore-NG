package com.humanfactor.emf.repository.server.persistence;

import java.util.List;
import java.util.ServiceLoader;

/**
 * Makes a datastore durable against power loss when the engine will not do it itself — the seam behind
 * {@code vellum.db.force-writes}.
 *
 * <h2>Why this exists</h2>
 * H2 issues no {@code fsync} while committing, at any {@code WRITE_DELAY}: the setting governs how promptly
 * bytes reach the operating system, not whether they reach the disk. So a file-backed H2 node survives a
 * process crash and loses every acknowledged commit to a power cut. Measured in
 * {@code H2PowerLossDurabilityTest}; the remedy and its cost are
 * {@code docs/design/the-forcing-filesystem.md}.
 *
 * <h2>Why it is an SPI rather than a class</h2>
 * The only way to make H2 flush is to interpose on its {@code FilePath} storage SPI, which means compiling
 * against H2. This module deliberately does not: its {@code pom.xml} carries H2 at <b>runtime</b> scope with a
 * comment saying the code touches only {@code java.sql}, because {@code repository-server} also serves
 * PostgreSQL and privileging one engine at compile time is how a portability claim quietly stops being true.
 *
 * <h2>Three answers, not two</h2>
 * The first version of this interface was {@code supports(url)} plus {@code enableFor(url)}, and it conflated
 * two different negatives: <em>nothing here can force writes for this URL</em> and <em>this engine is already
 * durable and needs nothing</em>. Both came back as "not supported", so {@code vellum.db.force-writes=true}
 * against a PostgreSQL URL <b>refused to start</b> — on an engine that fsyncs WAL before acknowledging, for an
 * operator asking for a guarantee they already had. A configuration shared between an H2 development box and a
 * PostgreSQL production one is ordinary, so this was not an exotic edge.
 *
 * <p>The fix is a third answer rather than a wider {@code supports}. Widening it would have reintroduced the
 * failure the narrowness was protecting against: <b>a provider that claims a URL and then does nothing is
 * indistinguishable, from the outside, from one that claims it because nothing is needed</b>. Only naming the
 * two cases separately tells them apart.
 *
 * <p>Collapsing the pair into one call is the other half. Two methods could disagree — claim a URL and then
 * refuse it, or the reverse — and nothing would have caught the contradiction. {@link Assurance} makes the
 * selection and the action the same decision.
 */
public interface StorageDurability {

    /** What a provider can say about one datastore. */
    sealed interface Assurance {

        /** Not this provider's engine. Says nothing about whether another can help. */
        record NotMine() implements Assurance {
        }

        /**
         * The engine already acknowledges only after a durable write, so there is nothing to add.
         *
         * <p>{@code reason} is carried so an operator who turned the setting on learns <em>why</em> it was a
         * no-op rather than being silently ignored — the distinction this whole seam is arranged around.
         *
         * <p><b>This is a claim about the engine's default configuration, not a measurement.</b> A PostgreSQL
         * server with {@code synchronous_commit = off} is not durable against power loss, and nothing reachable
         * from a JDBC URL can see that. The honest reading is "this engine does not need Vellum's help", not
         * "this deployment is safe".
         */
        record AlreadyDurable(String reason) implements Assurance {
        }

        /**
         * The provider installed what the engine needs; connect with {@code jdbcUrl}.
         *
         * <p>Returning the URL rather than only mutating global state keeps the effect visible to a test and a
         * launcher, and lets the seam carry remedies that are not filesystem interposition at all — SQLite's
         * {@code PRAGMA synchronous=FULL} is a connection setting expressed as a URL parameter.
         */
        record Forced(String jdbcUrl) implements Assurance {
        }
    }

    /**
     * What this provider can assure for {@code jdbcUrl}.
     *
     * <p>Must be <b>idempotent</b>: a launcher that assembles two nodes in one JVM calls this twice, and a
     * provider that rewrote a URL it had already rewritten would produce a scheme that does not exist. That
     * failure appears at the <em>second</em> node only — so every single-node deployment, every test that
     * starts one server and every developer laptop is fine, and it reaches production by construction.
     *
     * <p>Answer {@link Assurance.NotMine} for anything you do not handle. Breadth here converts a loud failure
     * into a silent one.
     */
    Assurance assure(String jdbcUrl);

    /** Every provider on the classpath, in {@link ServiceLoader} order. */
    static List<StorageDurability> available() {
        return ServiceLoader.load(StorageDurability.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
    }

    /**
     * The first provider's answer for {@code jdbcUrl}, or a failure naming what is missing.
     *
     * <p>Absence throws because durability is the one seam here where falling back would look like success: a
     * node with no provider starts, serves, acknowledges commits, and passes every check anyone would think to
     * run, diverging once, later, on a power cut. <b>A durability setting that can be silently ignored is worse
     * than one that does not exist</b>, because it also removes the operator's reason to look.
     *
     * <p>The message names the artifact to add, because an operator told only "no provider" has to guess.
     */
    static Assurance require(String jdbcUrl) {
        List<StorageDurability> providers = available();
        for (StorageDurability provider : providers) {
            Assurance assurance = provider.assure(jdbcUrl);
            if (!(assurance instanceof Assurance.NotMine)) {
                return assurance;
            }
        }
        throw new IllegalStateException(
                "vellum.db.force-writes is on and nothing can assure durable writes for this datastore: "
                        + jdbcUrl + ". Providers on the classpath: "
                        + (providers.isEmpty() ? "none" : providers.size())
                        + ". For a file-backed H2 URL add the repository-h2 artifact, which supplies one. "
                        + "Refusing to start rather than running unassured: the deployment asked for durability "
                        + "it would not have got, and would have found out on a power cut.");
    }

    /**
     * The URL to connect with once durability is assured — unchanged when the engine already provides it.
     *
     * <p>The convenience a launcher wants, kept beside {@link #require} rather than inside it so a caller that
     * cares <em>which</em> answer it got can still have it.
     */
    static String assuredUrl(String jdbcUrl) {
        Assurance assurance = require(jdbcUrl);
        return assurance instanceof Assurance.Forced forced ? forced.jdbcUrl() : jdbcUrl;
    }
}
