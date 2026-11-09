package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.vellum.rcp.ui.PlaintextConnectionGuard;
import com.vellum.rcp.ui.PlaintextPolicy;
import org.junit.Test;

/**
 * The rule that decides whether a connect would put a password on the wire in cleartext, and the policy value
 * that says what to do about it.
 *
 * <h2>Why this exists: it was named as a gap and the gap had a defect in it</h2>
 * {@code PlaintextConnectionGuard.isLoopback} / {@code exposesPassword} and {@link PlaintextPolicy} had <b>no
 * test at all</b> — recorded in the audit ledger as the price of ADR 0020's seams: every call site binds
 * explicitly, so the fall-back paths were dead code in this repository and the first adopter would have been
 * their first execution.
 *
 * <p>Writing the cases found that {@code isLoopback} answered {@code true} for
 * {@code 127.0.0.1.evil.com}. It ended {@code return h.startsWith("127.")} with the comment
 * <i>"127.0.0.0/8 is entirely loopback"</i> — true of the address block and not of the string prefix. A host
 * whose <em>name</em> began "127." was read as the local machine, so the guard permitted sending a password
 * unencrypted to a remote server, silently, whatever the policy. That is the exact failure the method's own
 * javadoc claims to prevent: it says the check is lexical so <i>"a hostile resolver can't turn a remote name
 * into a 'safe' verdict"</i> — and a hostile <em>name</em> could.
 *
 * <h2>Why these live here rather than beside the kit</h2>
 * {@code com.vellum.rcp.ui} has no test fragment, and whether it should is the one question ADR 0020 leaves
 * open (it is the same question as the freeze guard's home). This bundle already imports the kit and runs in the
 * Tycho tier, so the coverage lands now rather than waiting on that decision. If the kit ever gets a fragment,
 * these two classes are the first thing to move into it: nothing here needs a workbench, a display or a server.
 */
public final class ThePlaintextPasswordRuleTest {

    // ---- the loopback rule ---------------------------------------------------------------------------------

    @Test
    public void theLocalMachineIsRecognisedInItsUsualSpellings() {
        assertTrue(PlaintextConnectionGuard.isLoopback("localhost"));
        assertTrue("the name is case-insensitive", PlaintextConnectionGuard.isLoopback("LocalHost"));
        assertTrue(PlaintextConnectionGuard.isLoopback("127.0.0.1"));
        assertTrue("the whole of 127.0.0.0/8 is loopback, not just .0.0.1",
                PlaintextConnectionGuard.isLoopback("127.19.3.42"));
        assertTrue(PlaintextConnectionGuard.isLoopback("::1"));
        assertTrue("the expanded IPv6 form", PlaintextConnectionGuard.isLoopback("0:0:0:0:0:0:0:1"));
        assertTrue("an IPv6 literal in a URL carries brackets", PlaintextConnectionGuard.isLoopback("[::1]"));
        assertTrue("surrounding whitespace is a typing artefact, not a different host",
                PlaintextConnectionGuard.isLoopback("  127.0.0.1  "));
    }

    /**
     * The defect this class was written to catch: a <b>name</b> that merely starts "127." is not the local
     * machine.
     *
     * <p>Each of these resolves wherever its owner points it, and a {@code true} here means the guard would hand
     * a password to that host in cleartext without a word. The first is the one an attacker would actually
     * register.
     */
    @Test
    public void aHostnameThatMerelyLooksLikeLoopbackIsNotTheLocalMachine() {
        assertFalse("a registrable name beginning 127. — the whole point of the rule",
                PlaintextConnectionGuard.isLoopback("127.0.0.1.evil.com"));
        assertFalse(PlaintextConnectionGuard.isLoopback("127.example.com"));
        assertFalse("four labels, but not four numbers", PlaintextConnectionGuard.isLoopback("127.0.0.evil"));
        assertFalse("not an octet", PlaintextConnectionGuard.isLoopback("127.0.0.256"));
        assertFalse("a subdomain of a name we do trust is not that name",
                PlaintextConnectionGuard.isLoopback("localhost.evil.com"));
        assertFalse("12.7.0.1 is not 127.x", PlaintextConnectionGuard.isLoopback("12.7.0.1"));
        assertFalse(PlaintextConnectionGuard.isLoopback("1270.0.0.1"));
    }

    @Test
    public void nothingAndNonsenseAreNotTheLocalMachine() {
        assertFalse(PlaintextConnectionGuard.isLoopback(null));
        assertFalse(PlaintextConnectionGuard.isLoopback(""));
        assertFalse(PlaintextConnectionGuard.isLoopback("   "));
        assertFalse(PlaintextConnectionGuard.isLoopback("[]"));
    }

    /**
     * The dotted shorthands <b>are</b> recognised; the single 32-bit form is not, which over-warns.
     *
     * <h2>The first version of this case asserted the opposite, and it was the test that was wrong</h2>
     * It read "shorthand and alternative encodings are not recognised, and that is the safe direction" — written
     * to match a fix that would have validated a full dotted quad. But {@code 127.1} reaches the loopback
     * through every resolver, so rejecting it would have warned a user who was never at risk: a regression
     * dressed as caution. The rule that closes the hole without that cost is <em>every part is numeric</em>,
     * because a registrable name cannot have an all-digits final label.
     *
     * <p>{@code 2130706433} and {@code 0177.0.0.1} stay unrecognised — the first has one part that is not 127,
     * the second a part over 255. Both over-warn, which is the direction to err in, and neither is a name
     * anybody can register.
     */
    @Test
    public void theDottedShorthandsAreLoopbackButTheSingleNumberIsNot() {
        assertTrue("127.1 is loopback through every resolver; refusing it would warn a safe connection",
                PlaintextConnectionGuard.isLoopback("127.1"));
        assertTrue(PlaintextConnectionGuard.isLoopback("127.0.1"));
        assertFalse("the 32-bit form: one part, and it is not 127",
                PlaintextConnectionGuard.isLoopback("2130706433"));
        assertFalse("an octal spelling has a part over 255 and is not recognised",
                PlaintextConnectionGuard.isLoopback("0177.0.0.1"));
    }

    // ---- what that means for a password ------------------------------------------------------------------

    @Test
    public void onlyACleartextConnectionToARemoteHostExposesThePassword() {
        assertTrue("http to a remote host is the one case at risk",
                PlaintextConnectionGuard.exposesPassword("vellum.example.com", false));
        assertFalse("TLS protects it wherever it goes",
                PlaintextConnectionGuard.exposesPassword("vellum.example.com", true));
        assertFalse("cleartext never leaves the box",
                PlaintextConnectionGuard.exposesPassword("localhost", false));
        assertFalse(PlaintextConnectionGuard.exposesPassword("127.0.0.1", false));
        assertTrue("and the lookalike is remote, so it is at risk",
                PlaintextConnectionGuard.exposesPassword("127.0.0.1.evil.com", false));
    }

    @Test
    public void anUnattendedReconnectIsBlockedOnlyByRefuse() {
        assertTrue(PlaintextConnectionGuard.permitUnattended("vellum.example.com", false, PlaintextPolicy.ALLOW));
        assertTrue("warn's prompt belongs to the moment a user connects, not a background reconnect",
                PlaintextConnectionGuard.permitUnattended("vellum.example.com", false, PlaintextPolicy.WARN));
        assertFalse(PlaintextConnectionGuard.permitUnattended("vellum.example.com", false,
                PlaintextPolicy.REFUSE));
        assertTrue("a safe connection is permitted under every policy, refuse included",
                PlaintextConnectionGuard.permitUnattended("localhost", false, PlaintextPolicy.REFUSE));
    }

    // ---- the policy value, whose fall-back had no test ---------------------------------------------------

    @Test
    public void aPolicyIsReadFromItsNameWhateverTheCasing() {
        assertEquals(PlaintextPolicy.ALLOW, PlaintextPolicy.from("allow"));
        assertEquals(PlaintextPolicy.WARN, PlaintextPolicy.from("WARN"));
        assertEquals(PlaintextPolicy.REFUSE, PlaintextPolicy.from("Refuse"));
        assertEquals("a setting read out of a file arrives with whitespace",
                PlaintextPolicy.REFUSE, PlaintextPolicy.from("  refuse  "));
    }

    /**
     * The decision with no test under it until now, and it is security-relevant: anything unrecognised is
     * {@link PlaintextPolicy#WARN}.
     *
     * <p>Not {@code ALLOW}, because a renamed or corrupted setting must not silently become the least safe
     * option — that is how a security control disappears without anybody changing it. Not {@code REFUSE},
     * because a host whose configuration has drifted should still be able to connect after being told. The
     * middle value is the only one that is both safe and recoverable.
     */
    @Test
    public void anUnrecognisedPolicyFallsBackToWarnRatherThanAllow() {
        assertEquals(PlaintextPolicy.WARN, PlaintextPolicy.from(null));
        assertEquals(PlaintextPolicy.WARN, PlaintextPolicy.from(""));
        assertEquals(PlaintextPolicy.WARN, PlaintextPolicy.from("silent"));
        assertEquals("the workbench's own older spelling, which is NOT one of these names",
                PlaintextPolicy.WARN, PlaintextPolicy.from("plaintext.warn"));
    }
}
