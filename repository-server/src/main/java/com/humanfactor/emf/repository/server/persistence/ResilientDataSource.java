package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.resilience.CircuitBreaker;
import com.humanfactor.emf.repository.resilience.CircuitOpenException;
import com.humanfactor.emf.repository.resilience.Retry;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientException;
import java.util.logging.Logger;

/**
 * The datasource every {@code Jdbc*} store draws from, with {@link Retry} and a {@link CircuitBreaker} around
 * connection acquisition (production-readiness PROD-12).
 *
 * <p>PROD-12 claims "retry/backoff + circuit-breakers on DB and keyring/HSM calls". Both classes existed, were
 * unit-tested, and guarded nothing: no call site in the tree constructed either, and {@link CircuitOpenException}
 * was thrown by no production code. This is the DB half of that claim made true, at the one place worth guarding
 * — <b>getting a connection</b>, which is where a database blip, a failover, or an exhausted pool actually
 * surfaces. Wrapping individual statements instead would multiply the retry into the middle of transactions,
 * where a replay is not idempotent.
 *
 * <p><b>Only transient failures are retried</b>, and the definition is the driver's own: a
 * {@link SQLTransientException}, or a {@link SQLException} whose SQLSTATE class is {@code 08} (connection
 * exception). Everything else — a syntax error, a constraint violation, a bad credential — is rethrown on the
 * first attempt. That is the same discipline the {@code retryOn} predicate exists for on the crypto side, where
 * retrying a denied key-open would turn a refusal into a bypass: <b>a retry must never convert a decision into
 * an outcome</b>.
 *
 * <p>The breaker sits <em>outside</em> the retry on purpose. Retry rides out a blip; the breaker notices that
 * the blip has become an outage and stops every caller paying the full backoff to reach the same dead pool.
 * Once open, calls fail immediately with {@link CircuitOpenException} until the cooldown lets one probe through.
 *
 * <p>Everything other than {@link #getConnection()} delegates unchanged, including
 * {@link #getConnection(String, String)} — that overload names its own credentials rather than the pool's, so it
 * is not the fleet path this guards and is passed straight through.
 */
public final class ResilientDataSource implements DataSource, AutoCloseable {

    /** Attempts per acquisition — one try plus two retries, matching the {@link Retry} default posture. */
    static final int MAX_ATTEMPTS = 3;
    /** First backoff, doubling to the cap. Short: a caller is blocked on this. */
    static final long BASE_DELAY_MILLIS = 50;
    static final long MAX_DELAY_MILLIS = 500;
    /** Consecutive failures that open the breaker, and how long it stays open before probing. */
    static final int FAILURE_THRESHOLD = 5;
    static final long COOLDOWN_MILLIS = 10_000;

    private final DataSource delegate;
    private final Retry retry;
    private final CircuitBreaker breaker;

    public ResilientDataSource(DataSource delegate) {
        this(delegate, new Retry(MAX_ATTEMPTS, BASE_DELAY_MILLIS, MAX_DELAY_MILLIS,
                        ResilientDataSource::isTransient),
                new CircuitBreaker("db", FAILURE_THRESHOLD, COOLDOWN_MILLIS));
    }

    /** Test seam: supply a retry with a no-op sleeper and a breaker with a short cooldown. */
    ResilientDataSource(DataSource delegate, Retry retry, CircuitBreaker breaker) {
        this.delegate = delegate;
        this.retry = retry;
        this.breaker = breaker;
    }

    /**
     * Whether {@code e} is a connection-level blip worth another attempt. Deliberately narrow: a driver that
     * says nothing specific is treated as permanent, because retrying an unknown failure is how a retry turns a
     * clean error into a slow one.
     */
    static boolean isTransient(Exception e) {
        if (e instanceof SQLTransientException) {
            return true;
        }
        if (e instanceof SQLException sql) {
            String state = sql.getSQLState();
            return state != null && state.startsWith("08"); // SQLSTATE class 08 — connection exception
        }
        return false;
    }

    /** The breaker's state, for the readiness probe and for tests. */
    public CircuitBreaker.State circuitState() {
        return breaker.state();
    }

    @Override
    public Connection getConnection() throws SQLException {
        try {
            return breaker.call(() -> retry.call(delegate::getConnection));
        } catch (SQLException | RuntimeException e) {
            throw e; // includes CircuitOpenException — the breaker is open, so fail now rather than queue
        } catch (Exception e) {
            throw new SQLException("could not acquire a database connection", e);
        }
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return delegate.getConnection(username, password);
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return delegate.getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        delegate.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        delegate.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return delegate.getLoginTimeout();
    }

    @Override
    public Logger getParentLogger() {
        try {
            return delegate.getParentLogger();
        } catch (java.sql.SQLFeatureNotSupportedException e) {
            return Logger.getLogger(ResilientDataSource.class.getName());
        }
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        return iface.isInstance(this) ? iface.cast(this) : delegate.unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || delegate.isWrapperFor(iface);
    }

    /** Closes the wrapped pool, so the launcher's shutdown closer reaches it through this decorator. */
    @Override
    public void close() throws Exception {
        if (delegate instanceof AutoCloseable closeable) {
            closeable.close();
        }
    }
}
