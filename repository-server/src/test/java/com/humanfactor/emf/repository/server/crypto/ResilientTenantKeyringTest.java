package com.humanfactor.emf.repository.server.crypto;

import com.humanfactor.emf.repository.crypto.CipherException;
import com.humanfactor.emf.repository.crypto.PayloadCipher;
import com.humanfactor.emf.repository.crypto.TenantKeyring;
import com.humanfactor.emf.repository.resilience.CircuitBreaker;
import com.humanfactor.emf.repository.resilience.CircuitOpenException;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The keyring half of PROD-12, at the level where the distinction it turns on can be seen: <b>a reachability
 * failure and a refusal are different things</b>, and a guard that treats them alike is worse than no guard.
 *
 * <p>A blip talking to the salt store — or to whatever HSM sits behind the {@link TenantKeyring} seam — should
 * be ridden out; key derivation is idempotent, so replaying it is safe. A {@link CipherException} is the
 * keyring answering <em>no</em>, and the two mistakes available here point in opposite directions:
 *
 * <ul>
 *   <li><b>Retrying a refusal</b> replays a denied key-open, which is the "a retry must never convert a
 *       decision into an outcome" failure {@link com.humanfactor.emf.repository.resilience.Retry} was written
 *       to avoid — pinned by {@link #aRefusalIsAnsweredOnceAndNotReplayed}.</li>
 *   <li><b>Counting a refusal as a dependency failure</b> is the quieter one and the more damaging:
 *       {@link #refusalsDoNotOpenTheBreakerForEveryOtherTenant} shows one crypto-shredded tenant, polled by
 *       clients that have not noticed it is gone, driving the breaker to its threshold and taking key
 *       acquisition down for every tenant on the node. A control that manufactures an outage out of a
 *       completed deletion is a liability, and nothing above this layer could tell the two apart afterwards.</li>
 * </ul>
 */
class ResilientTenantKeyringTest {

    /** A keyring whose {@code cipherFor} does whatever the supplied function says, and counts its calls. */
    private static final class ScriptedKeyring implements TenantKeyring {
        private final Function<Integer, RuntimeException> script;
        private final AtomicInteger calls = new AtomicInteger();

        ScriptedKeyring(Function<Integer, RuntimeException> script) {
            this.script = script;
        }

        @Override
        public PayloadCipher cipherFor(String tenant) {
            RuntimeException failure = script.apply(calls.incrementAndGet());
            if (failure != null) {
                throw failure;
            }
            return new PayloadCipher() {
                @Override
                public byte[] seal(byte[] plaintext) {
                    return plaintext;
                }

                @Override
                public byte[] open(byte[] sealed) {
                    return sealed;
                }
            };
        }

        int calls() {
            return calls.get();
        }
    }

    /** The shape a blip actually arrives in: the salt store wraps its SQLException, so the chain must be walked. */
    private static RuntimeException transientBlip() {
        return new IllegalStateException("reading the tenant key salt failed",
                new SQLException("connection reset", "08006"));
    }

    /** A blip that clears on its own is ridden out, and the caller never sees it. */
    @Test
    void aTransientFailureIsRetriedUntilItClears() {
        ScriptedKeyring delegate = new ScriptedKeyring(call -> call <= 2 ? transientBlip() : null);
        ResilientTenantKeyring keyring = new ResilientTenantKeyring(delegate);

        assertNotNull(keyring.cipherFor("acme"),
                "a transient salt-store failure reached the caller, so a momentary database blip fails a "
                        + "checkout instead of being ridden out");
        assertEquals(3, delegate.calls(), "the retry did not make the attempts it claims to");
    }

    /** ...and a failure the driver does not call transient is not retried into a slow death. */
    @Test
    void aPermanentFailureFailsOnTheFirstAttempt() {
        ScriptedKeyring delegate = new ScriptedKeyring(call -> new IllegalStateException("schema is wrong"));
        ResilientTenantKeyring keyring = new ResilientTenantKeyring(delegate);

        assertThrows(IllegalStateException.class, () -> keyring.cipherFor("acme"));
        assertEquals(1, delegate.calls(),
                "a permanent failure was retried " + delegate.calls() + " times, turning a clean error into "
                        + "a slow one");
    }

    /**
     * A refused key is asked for exactly once. Retrying it would replay a denied key-open — the shape that
     * turns a refusal into a bypass on a keyring whose denials are not deterministic.
     */
    @Test
    void aRefusalIsAnsweredOnceAndNotReplayed() {
        ScriptedKeyring delegate = new ScriptedKeyring(call -> new ShreddedTenantException("acme"));
        ResilientTenantKeyring keyring = new ResilientTenantKeyring(delegate);

        assertThrows(ShreddedTenantException.class, () -> keyring.cipherFor("acme"),
                "the guard swallowed the refusal, which is the one outcome it must never do");
        assertEquals(1, delegate.calls(),
                "a shredded tenant's key was asked for " + delegate.calls() + " times: the guard is retrying a "
                        + "decision");
    }

    /**
     * <b>One shredded tenant must not take the node's keyring down.</b> Ten refusals — twice the breaker's
     * threshold — and the circuit is still closed, and another tenant's key is still obtainable.
     *
     * <p>This is the test that exists because the obvious implementation fails it. Run the delegate call
     * through the breaker without separating refusals from failures and the fifth refusal opens the circuit;
     * every tenant on the node then fails key acquisition for the cooldown, and the trigger was a deletion
     * that worked exactly as designed.
     */
    @Test
    void refusalsDoNotOpenTheBreakerForEveryOtherTenant() {
        ScriptedKeyring delegate = new ScriptedKeyring(
                call -> call <= 10 ? new ShreddedTenantException("gone") : null);
        ResilientTenantKeyring keyring = new ResilientTenantKeyring(delegate);

        for (int i = 0; i < 10; i++) {
            assertThrows(ShreddedTenantException.class, () -> keyring.cipherFor("gone"));
        }

        assertEquals(CircuitBreaker.State.CLOSED, keyring.circuitState(),
                "refusing a shredded tenant opened the keyring breaker: one completed deletion, polled by "
                        + "clients that have not noticed, is now a node-wide key outage");
        assertNotNull(keyring.cipherFor("acme"),
                "another tenant's key became unobtainable because a different tenant had been deleted");
    }

    /** A sustained outage, by contrast, does open the breaker — and then fails fast rather than queueing. */
    @Test
    void aSustainedOutageOpensTheBreakerAndThenFailsFast() {
        ScriptedKeyring delegate = new ScriptedKeyring(call -> transientBlip());
        ResilientTenantKeyring keyring = new ResilientTenantKeyring(delegate);

        for (int i = 0; i < ResilientTenantKeyring.FAILURE_THRESHOLD; i++) {
            assertThrows(IllegalStateException.class, () -> keyring.cipherFor("acme"));
        }
        assertEquals(CircuitBreaker.State.OPEN, keyring.circuitState(),
                "the breaker never opened, so every caller keeps paying the full backoff against a dead store");

        int before = delegate.calls();
        assertThrows(CircuitOpenException.class, () -> keyring.cipherFor("acme"),
                "an open breaker did not fail fast");
        assertEquals(before, delegate.calls(), "an open breaker still called the keyring");
    }

    /** The guard is transparent when nothing is wrong: the delegate's cipher comes back, called once. */
    @Test
    void aHealthyKeyringIsCalledOnceAndPassedThrough() {
        ScriptedKeyring delegate = new ScriptedKeyring(call -> null);
        ResilientTenantKeyring keyring = new ResilientTenantKeyring(delegate);

        assertNotNull(keyring.cipherFor("acme"));
        assertEquals(1, delegate.calls());
    }

    /** A refusal that is not a CipherException is still a failure — the guard does not widen the exemption. */
    @Test
    void onlyCipherExceptionsCountAsRefusals() {
        ScriptedKeyring delegate = new ScriptedKeyring(call -> new CipherException("no key", null));
        assertThrows(CipherException.class, () -> new ResilientTenantKeyring(delegate).cipherFor("acme"));
        assertEquals(1, delegate.calls());
    }
}
