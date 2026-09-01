package com.humanfactor.emf.repository.server.crypto;

import com.humanfactor.emf.repository.crypto.CipherException;
import com.humanfactor.emf.repository.crypto.PayloadCipher;
import com.humanfactor.emf.repository.crypto.TenantKeyring;
import com.humanfactor.emf.repository.resilience.CircuitBreaker;
import com.humanfactor.emf.repository.resilience.CircuitOpenException;
import com.humanfactor.emf.repository.resilience.Retry;

import java.sql.SQLException;
import java.sql.SQLTransientException;

/**
 * {@link Retry} and a {@link CircuitBreaker} around <b>key acquisition</b> — the keyring half of PROD-12's
 * "retry/backoff + circuit-breakers on DB and keyring/HSM calls", which {@code ResilientDataSource} closed
 * only for the database.
 *
 * <p><b>Why a second guard, when the datasource is already guarded.</b> Two reasons, and the first is the one
 * that matters in a deployment. {@link TenantKeyring} is the KMS/HSM seam: the shipped implementation derives
 * keys over a salt table, but the interface exists so an HSM-backed keyring drops in behind it, and an
 * appliance's failures are network calls no database guard covers. The guard belongs on the seam, not on one
 * implementation's storage. Second, even for the shipped implementation the guards cover different failures:
 * {@code ResilientDataSource} retries {@code getConnection()} and deliberately stops there, because replaying
 * an arbitrary statement mid-transaction is not idempotent. Deriving a key is idempotent — a salt read, or an
 * insert whose primary-key race already resolves to the winner's value — so it can be retried at a level the
 * connection guard cannot reach.
 *
 * <p><b>Only {@code cipherFor} is guarded.</b> Not {@code seal} and {@code open}: those are the cryptographic
 * operations themselves, and a failing {@code open} is a wrong key or a tampered blob — a <em>decision</em>.
 * Retrying it is the bypass {@link Retry}'s own javadoc warns about, and a breaker in front of it would be a
 * breaker that trips on being told no. {@link #shred} is unguarded for a different reason: it is a rare,
 * irreversible, operator-confirmed action, and an operator watching it fail should learn that in the moment,
 * not after a second of silent retries that may leave them unsure whether it took effect.
 *
 * <p><b>A refusal is not a failure.</b> This is the subtle half, and getting it wrong builds a control that
 * causes the outage it exists to prevent. A {@link CipherException} from the delegate — most concretely a
 * {@link ShreddedTenantException} — means the keyring is healthy and answered <em>no</em>. If that counted as
 * a failure, a single deleted tenant whose stale clients keep asking for it would drive the breaker's
 * consecutive-failure count to the threshold and open the circuit for <b>every other tenant on the node</b>:
 * one tenant's completed deletion becomes a fleet-wide key outage. So a refusal is carried back through the
 * guard as an ordinary result and rethrown to the caller here — never retried, never counted, never converted
 * into an outcome.
 *
 * <p>A sustained outage opens the breaker on its own circuit — named {@code keyring}, not {@code db}, so a
 * failing HSM does not trip the database's breaker or vice versa — and callers then get an immediate
 * {@link CircuitOpenException} instead of each paying the full backoff to reach the same dead dependency.
 *
 * <p>Transience is judged the same way {@code ResilientDataSource} judges it, walking the cause chain because
 * the salt store wraps its {@link SQLException}s: a {@link SQLTransientException}, or SQLSTATE class
 * {@code 08} (connection exception). Anything else is permanent and fails on the first attempt.
 */
public final class ResilientTenantKeyring implements TenantKeyring {

    /** Attempts per acquisition — one try plus two retries, matching the datasource guard's posture. */
    static final int MAX_ATTEMPTS = 3;
    static final long BASE_DELAY_MILLIS = 50;
    static final long MAX_DELAY_MILLIS = 500;
    /** Consecutive reachability failures that open the breaker, and the cooldown before it probes again. */
    static final int FAILURE_THRESHOLD = 5;
    static final long COOLDOWN_MILLIS = 10_000;

    private final TenantKeyring delegate;
    private final Retry retry;
    private final CircuitBreaker breaker;

    public ResilientTenantKeyring(TenantKeyring delegate) {
        this(delegate, new Retry(MAX_ATTEMPTS, BASE_DELAY_MILLIS, MAX_DELAY_MILLIS,
                        ResilientTenantKeyring::isTransient),
                new CircuitBreaker("keyring", FAILURE_THRESHOLD, COOLDOWN_MILLIS));
    }

    /** Test seam: a retry with a no-op sleeper, a breaker with a short cooldown. */
    ResilientTenantKeyring(TenantKeyring delegate, Retry retry, CircuitBreaker breaker) {
        this.delegate = delegate;
        this.retry = retry;
        this.breaker = breaker;
    }

    /**
     * What one guarded acquisition produced: a cipher, or the keyring's refusal to mint one. Both are
     * <em>answers</em>, which is why the refusal travels in the result rather than as an exception — see the
     * class javadoc on why counting a refusal as a failure turns one deleted tenant into a node-wide outage.
     */
    private record Outcome(PayloadCipher cipher, CipherException refusal) { }

    /**
     * Whether {@code e} — or anything it wraps — is a reachability blip worth another attempt. The salt store
     * rethrows {@link SQLException} as {@link IllegalStateException}, so the chain must be walked; a guard that
     * only inspected the top frame would find nothing transient and never retry anything.
     */
    static boolean isTransient(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof SQLTransientException) {
                return true;
            }
            if (t instanceof SQLException sql) {
                String state = sql.getSQLState();
                if (state != null && state.startsWith("08")) { // SQLSTATE class 08 — connection exception
                    return true;
                }
            }
        }
        return false;
    }

    /** The breaker's state, for the readiness probe and for tests. */
    public CircuitBreaker.State circuitState() {
        return breaker.state();
    }

    @Override
    public PayloadCipher cipherFor(String tenant) {
        Outcome outcome;
        try {
            outcome = breaker.call(() -> retry.call(() -> {
                try {
                    return new Outcome(delegate.cipherFor(tenant), null);
                } catch (CipherException refusal) {
                    return new Outcome(null, refusal); // an answer, not a failure
                }
            }));
        } catch (RuntimeException e) {
            throw e; // includes CircuitOpenException — an open breaker fails fast, never fabricating a cipher
        } catch (Exception e) {
            throw new IllegalStateException("could not acquire the key for tenant " + tenant, e);
        }
        if (outcome.refusal() != null) {
            throw outcome.refusal();
        }
        return outcome.cipher();
    }

    /** Delegates unguarded; see the class javadoc for why an operator's shred fails in the moment. */
    @Override
    public void shred(String tenant) {
        delegate.shred(tenant);
    }
}
