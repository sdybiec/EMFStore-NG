package com.humanfactor.emf.repository.launch;

import com.humanfactor.emf.repository.server.persistence.StorageDurability;

/**
 * A {@link StorageDurability} provider that "forces" writes for a scheme no engine uses, so this module can
 * exercise the launcher's forced-writes path end to end.
 *
 * <h2>Why a stand-in rather than the real thing</h2>
 * The only real forcing provider lives in {@code repository-h2}, which depends on this module — so it can never
 * be on this module's test classpath, and the alternative to a stand-in is not "the real provider here" but "no
 * coverage here at all". What is under test is the launcher's half of the contract: that a rewritten URL reaches
 * {@link ServerLauncher.Config} and that the banner reports it. Whether H2's provider rewrites correctly is its
 * own module's question, answered by {@code H2ForcingDurabilityTest}.
 *
 * <p>It claims a scheme that is not a database ({@code jdbc:stub-forcing:}) precisely so it cannot be mistaken
 * for one: a stand-in that claimed {@code jdbc:h2:file:} would shadow the real provider wherever both were on a
 * classpath, and the first sign would be a node that reported forced writes while forcing nothing.
 */
public final class StubForcingDurability implements StorageDurability {

    /** The scheme this provider claims. Not a real driver; nothing will ever connect with it. */
    public static final String PREFIX = "jdbc:stub-forcing:";

    /** What a rewrite looks like — the shape matters, the spelling does not. */
    public static final String FORCED_PREFIX = "jdbc:stub-forcing:forced:";

    @Override
    public Assurance assure(String jdbcUrl) {
        if (jdbcUrl == null || !jdbcUrl.startsWith(PREFIX)) {
            return new Assurance.NotMine();
        }
        if (jdbcUrl.startsWith(FORCED_PREFIX)) {
            return new Assurance.Forced(jdbcUrl); // idempotent, as the contract requires
        }
        return new Assurance.Forced(FORCED_PREFIX + jdbcUrl.substring(PREFIX.length()));
    }
}
