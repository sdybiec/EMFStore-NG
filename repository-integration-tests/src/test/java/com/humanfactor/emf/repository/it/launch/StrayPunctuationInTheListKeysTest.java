package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.SessionId;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A repeated entry in a comma-separated config list must not stop the node booting.</b>
 *
 * <h2>Where this came from</h2>
 *
 * The governance-mapping fix one commit ago raised a question rather than answering it: which <em>other</em>
 * launcher parsers discard or choke on input without saying so. The sweep covered all nine {@code split(",")}
 * sites in {@code ServerLauncher} and found <b>no second silent drop</b> — `vellum.tenants`,
 * {@code vellum.allowed-origins} and {@code vellum.soft-conflicts.containment-features} all trim and drop
 * empty elements, which is punctuation carrying no name; {@code vellum.auth.provider} already refuses an
 * unknown token by name; {@code vellum.users} already refuses an entry without its colon.
 *
 * <p>It found the opposite defect twice. {@code vellum.operators} and
 * {@code vellum.auth.local.password-denylist} were built with {@code Set.of(raw.split(...))}, and
 * {@code Set.of} <b>throws on a duplicate element</b> — so {@code VELLUM_OPERATORS=ana,ana} refused to start
 * the node with {@code java.lang.IllegalArgumentException: duplicate element: ana}, a message that names no
 * key, no file and no setting. A repeated name in a comma list is a typo that means exactly what it says
 * once; the same two parsers also admitted an empty-string element from a leading or doubled comma, which is
 * an operator named "" and a denied password of "".
 *
 * <h2>What is asserted</h2>
 *
 * That the node boots and the setting still works, through the operator gate and the password policy rather
 * than through the parsed value: both of these keys are read once into a {@code Set} that nothing exposes, so
 * "the list parsed" is only interesting if the thing it feeds still bites. Each test therefore pairs the
 * tolerated punctuation with the control that the setting is doing its job — a denylist that stopped denying
 * would pass a boot assertion on its own.
 */
class StrayPunctuationInTheListKeysTest {

    @Test
    void aDuplicatedOperatorBootsAndTheOperatorStillWorks() {
        try (ServerLauncher.Node node = ServerLauncher.launch(memoryConfig("ana,ana"))) {
            SessionId ana = node.sessions().login(new Credentials("ana", "pw")).id();
            assertDoesNotThrow(() -> node.admin().campaignTypes(ana),
                    "the node booted with a duplicated operator and ana is not an operator, so the duplicate "
                            + "cost her the role rather than being ignored");
        }
    }

    /** Stray commas carry no name, and the entry between them keeps its role. */
    @Test
    void strayCommasInTheOperatorListAreIgnored() {
        try (ServerLauncher.Node node = ServerLauncher.launch(memoryConfig(",ana,,"))) {
            SessionId ana = node.sessions().login(new Credentials("ana", "pw")).id();
            assertDoesNotThrow(() -> node.admin().campaignTypes(ana),
                    "stray commas either stopped the boot or cost ana the operator role");
        }
    }

    /**
     * The denylist half, asserted through the policy it feeds: a repeated entry boots, and the password it
     * names is still refused when an operator tries to create a user with it.
     */
    @Test
    void aDuplicatedDenylistEntryBootsAndTheDenylistStillBites() {
        try (ServerLauncher.Node node = ServerLauncher.launch(localConfig("password,password"))) {
            SessionId root = node.sessions().login(new Credentials("root", "hunter2-and-then-some")).id();

            IllegalArgumentException denied = assertThrows(IllegalArgumentException.class,
                    () -> node.admin().createLocalUser(root, "bob", "password"),
                    "the node booted with a duplicated denylist entry and then allowed the denied password, so "
                            + "the duplicate cost the whole list rather than being ignored");
            assertTrue(denied.getMessage().contains("too common"),
                    "the refusal did not come from the deny list -- the length floor and the list both refuse a "
                            + "password, and only the list's message says which. 'password' is eight characters "
                            + "against a floor of eight precisely so that this cannot be the floor: "
                            + denied.getMessage());

            assertDoesNotThrow(() -> node.admin().createLocalUser(root, "carol", "a-long-undenied-secret"),
                    "an undenied password was refused too, so the assertion above is not about the denylist -- "
                            + "it would pass against a node that refused every user creation");
        }
    }

    /**
     * <b>{@code vellum.users} naming one user twice with two passwords is refused, not resolved by order.</b>
     *
     * <h2>Why this one refuses where the two above tolerate</h2>
     *
     * The elements of this list have two halves, which is what makes a repeat ambiguous: {@code ana,ana} says
     * one thing twice, {@code ana:x,ana:y} says two different things and the map kept whichever came last.
     * Appending a rotated credential to a long line therefore worked or didn't <b>depending on which side of
     * the old entry it was typed</b>, with the discarded password failing to log in and nothing saying why.
     *
     * <p>That is the rule the last two commits wrote into {@code names} and {@code parsePairs} — tolerate the
     * unambiguous, refuse the ambiguous — reaching the one list where both halves of it apply at once.
     *
     * <h2>The assertion that is about more than the refusal</h2>
     *
     * The message must <b>not</b> contain either password. Every other refusal in this area deliberately
     * echoes the offending value, because naming it is most of a configuration error's worth; here that habit
     * would write a credential into the boot log, so the assertion pins the absence as well as the presence.
     */
    @Test
    void oneUserWithTwoPasswordsFailsTheBootWithoutEchoingEither() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> ServerLauncher.Config.fromEnvironment(env(Map.of(
                        "VELLUM_USERS", "ana:first-secret,bob:pw,ana:second-secret",
                        "VELLUM_OPERATORS", "ana"))),
                "vellum.users gave ana two passwords and the node started anyway, so one of them silently won "
                        + "on write order -- the credential an operator believes they set may be the discarded "
                        + "one, and a failed login is the only symptom");

        assertTrue(refused.getMessage().contains("ana") && refused.getMessage().contains("vellum.users"),
                "the refusal must name the key and the user: " + refused.getMessage());
        assertFalse(refused.getMessage().contains("first-secret")
                        || refused.getMessage().contains("second-secret"),
                "the refusal echoed a password into the boot log, which is the one value in this class's "
                        + "messages that must not appear in one: " + refused.getMessage());
    }

    /** An exact repeat says one thing twice: unambiguous, so it boots and the user still works. */
    @Test
    void anExactlyRepeatedUserEntryIsTolerated() {
        try (ServerLauncher.Node node = ServerLauncher.launch(ServerLauncher.Config.fromEnvironment(env(Map.of(
                "VELLUM_USERS", "ana:pw,ana:pw",
                "VELLUM_OPERATORS", "ana"))))) {
            SessionId ana = node.sessions().login(new Credentials("ana", "pw")).id();
            assertDoesNotThrow(() -> node.admin().campaignTypes(ana),
                    "an entry written twice identically was treated as a conflict, which refuses a line that "
                            + "states one credential -- the same over-strictness the comma tests above guard "
                            + "against, one list over");
        }
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    /** The memory provider: {@code vellum.users} supplies ana, and {@code vellum.operators} is the subject. */
    private static ServerLauncher.Config memoryConfig(String operators) {
        return ServerLauncher.Config.fromEnvironment(env(Map.of(
                "VELLUM_USERS", "ana:pw,bob:pw",
                "VELLUM_OPERATORS", operators)));
    }

    /**
     * The local provider, because the password denylist only exists there: a bootstrap admin who is also the
     * operator, a short-but-legal iteration count, and a length floor low enough that {@code password} is
     * refused by the deny list rather than by its length — otherwise the test would pass with no list at all.
     */
    private static ServerLauncher.Config localConfig(String denylist) {
        return ServerLauncher.Config.fromEnvironment(env(Map.of(
                "VELLUM_AUTH_PROVIDER", "local",
                "VELLUM_AUTH_LOCAL_PBKDF2_ITERATIONS", "10000",
                "VELLUM_AUTH_LOCAL_BOOTSTRAP_USERNAME", "root",
                "VELLUM_AUTH_LOCAL_BOOTSTRAP_PASSWORD", "hunter2-and-then-some",
                "VELLUM_AUTH_LOCAL_MIN_PASSWORD_LENGTH", "8",
                "VELLUM_AUTH_LOCAL_PASSWORD_DENYLIST", denylist,
                "VELLUM_OPERATORS", "root")));
    }

    private static Map<String, String> env(Map<String, String> extra) {
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0"));
        env.putAll(extra);
        return env;
    }
}
