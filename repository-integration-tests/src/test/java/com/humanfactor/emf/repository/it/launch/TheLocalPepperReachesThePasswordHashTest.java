package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Credentials;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * <b>{@code vellum.auth.local.pepper} is what makes a stolen credential table unusable, and nothing asserted
 * that the launcher gives it to the hasher.</b>
 *
 * <h2>The gap</h2>
 *
 * A pepper is a server-side secret mixed into every password digest and deliberately <em>not</em> stored
 * beside it: the salt stops one stolen hash from helping with the next, and the pepper stops the whole stolen
 * table from being attacked at all without a secret the database never held.
 *
 * <p>{@code Pbkdf2PasswordHasherTest} covers the hasher — it is the only test in the tree that names a pepper.
 * It constructs the hasher with one, so it is green whether or not {@code ServerLauncher} ever passes
 * {@code auth.localPepper()} to it. Drop that argument and every test in this repository still passes while
 * every deployment that configured a pepper hashes without one: the operator's database is as attackable as it
 * was before they set the key, and nothing anywhere reports a difference.
 *
 * <p>This is the sixth key-to-effect wire checked by the same question in this session, chosen for the same
 * reason the residency one was: of the keys whose second link was unverified, this is one whose silent absence
 * weakens a security property rather than removing a feature.
 *
 * <h2>The observable, and the direct one that would have been vacuous</h2>
 *
 * Hashing with a pepper is only meaningful if hashing <em>without</em> it produces a digest that no longer
 * verifies, so the assertion is exactly that: a credential written by a peppered node is <b>refused</b> on a
 * node reading the same store without the pepper, and <b>refused</b> again under a different one. That is the
 * property an operator is buying, stated as behaviour on the real login path.
 *
 * <p>The seemingly more direct assertion — read the stored digests of two nodes seeded with the same password
 * and different peppers, and check they differ — <b>proves nothing</b>, because the hasher salts per
 * credential and the digests differ on every seeding regardless. It is written down here because it is the
 * assertion this class would have shipped if the observable had not been checked against what it can
 * distinguish.
 *
 * <h2>Why the control is the whole test</h2>
 *
 * A refused login is the easiest result in this file to produce by accident: a store that did not persist, a
 * bootstrap admin that re-seeded, a throttle that locked the account, a provider that was never the local one.
 * Every one of those refuses too. So the control relaunches the same store with the <em>same</em> pepper and
 * requires the login to succeed, and the two failing cases differ from it in one environment variable.
 */
class TheLocalPepperReachesThePasswordHashTest {

    private static final String USER = "root";
    private static final String PASSWORD = "correct-horse-battery-staple";
    private static final String PEPPER = "a-pepper-the-database-never-holds";

    @Test
    void aCredentialHashedWithAPepperIsRefusedOnANodeWithoutIt() {
        String url = seedPepperedStore("pepper-dropped");

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), datasource(url))) {
            AuthenticationException refused = assertThrows(AuthenticationException.class,
                    () -> node.sessions().login(new Credentials(USER, PASSWORD)),
                    "a credential hashed by a node with vellum.auth.local.pepper set authenticated on a node "
                            + "with no pepper at all. Then the pepper is not in the digest -- the launcher is "
                            + "not handing auth.localPepper() to the Pbkdf2PasswordHasher -- and an operator "
                            + "who set the key has a credential table that is exactly as attackable as it was "
                            + "before, with nothing reporting the difference. Pbkdf2PasswordHasherTest stays "
                            + "green through this, because it constructs the hasher with a pepper itself");
            assertEquals("invalid credentials", refused.getMessage(),
                    "the refusal came from somewhere other than the password check (a lockout, a missing user, "
                            + "a provider that is not local), so it is not evidence about the pepper: "
                            + refused.getMessage());
        }
    }

    /** The same store under a <em>different</em> pepper: not just absent-vs-present, which a null check satisfies. */
    @Test
    void aCredentialHashedWithOnePepperIsRefusedUnderAnother() {
        String url = seedPepperedStore("pepper-changed");

        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(url, Map.of("VELLUM_AUTH_LOCAL_PEPPER", PEPPER + "-rotated")), datasource(url))) {
            assertThrows(AuthenticationException.class,
                    () -> node.sessions().login(new Credentials(USER, PASSWORD)),
                    "rotating the pepper left the old credential authenticating, so the digest does not depend "
                            + "on the pepper's value -- only, at most, on whether one was present. A pepper that "
                            + "cannot be rotated is not a secret an operator can respond to a leak with");
        }
    }

    /**
     * The control, and what gives both refusals above their meaning: the same store, the same pepper, the login
     * served. Without it each of them passes against a node that refuses every login for any reason.
     */
    @Test
    void theSamePepperStillAuthenticates() {
        String url = seedPepperedStore("pepper-kept");

        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(url, Map.of("VELLUM_AUTH_LOCAL_PEPPER", PEPPER)), datasource(url))) {
            assertDoesNotThrow(() -> node.sessions().login(new Credentials(USER, PASSWORD)),
                    "the credential a peppered node wrote does not authenticate on an identically peppered node "
                            + "reading the same store. Then the refusals above are not about the pepper: the "
                            + "store is not persisting, the bootstrap admin is re-seeding over itself, or the "
                            + "local provider is not the one answering");
        }
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    /**
     * Boots a node whose {@code local} provider seeds its bootstrap admin into a JDBC credential store, hashed
     * with {@link #PEPPER}, and returns the store's URL. The node is closed; the H2 database outlives it, which
     * is what lets the second launch read a digest it did not write — the real sequence, since a pepper is a
     * deployment secret and the hashes predate any change to it.
     */
    private static String seedPepperedStore(String name) {
        String url = "jdbc:h2:mem:" + name + "-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(url, Map.of("VELLUM_AUTH_LOCAL_PEPPER", PEPPER)), datasource(url))) {
            assertDoesNotThrow(() -> node.sessions().login(new Credentials(USER, PASSWORD)),
                    "the seeding node could not authenticate the admin it had just bootstrapped, so nothing "
                            + "below is about a pepper");
        }
        return url;
    }

    private static JdbcDataSource datasource(String url) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);
        return ds;
    }

    /**
     * The {@code local} provider over a JDBC credential store. The iteration count is pinned to the hasher's
     * floor rather than left at the 600k default: the claim is about which secret enters the digest, and four
     * PBKDF2 hashes per test at production cost buys nothing.
     */
    private static ServerLauncher.Config config(String jdbcUrl, Map<String, String> extra) {
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_DB_URL", jdbcUrl,
                "VELLUM_AUTH_PROVIDER", "local",
                "VELLUM_AUTH_LOCAL_PBKDF2_ITERATIONS", "10000",
                "VELLUM_AUTH_LOCAL_BOOTSTRAP_USERNAME", USER,
                "VELLUM_AUTH_LOCAL_BOOTSTRAP_PASSWORD", PASSWORD,
                "VELLUM_OPERATORS", USER));
        env.putAll(extra);
        return ServerLauncher.Config.fromEnvironment(env);
    }
}
