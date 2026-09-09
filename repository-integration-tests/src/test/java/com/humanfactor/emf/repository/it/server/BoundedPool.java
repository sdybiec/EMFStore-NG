package com.humanfactor.emf.repository.it.server;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * A {@link DataSource} that caps concurrent connections, so "what happens when the pool runs out" becomes a
 * measurement instead of a guess.
 *
 * <h2>Why a semaphore rather than a real pool</h2>
 * A production pool (HikariCP and friends) does two things at once: it reuses physical connections, and it bounds
 * how many can be checked out. Only the bound is under test here, and mixing in reuse would put connection-setup
 * cost inside numbers that are supposed to be about contention. A semaphore in front of the real
 * {@code DataSource} isolates the bound exactly, and — more usefully — it lets every wait be timed and every
 * refusal counted, which a real pool reports only in aggregate if at all.
 *
 * <p>The borrow timeout is what turns a deadlock into evidence. Without one, a thread that can never get a
 * connection blocks forever and the benchmark hangs with nothing to show; with one, the same condition surfaces
 * as a timeout count and a wait-time distribution, which is a report rather than a symptom.
 *
 * <h2>The nesting this exists to expose</h2>
 * {@code JdbcCommitCoordinator.inCriticalSection} borrows a connection and holds it — with an open transaction —
 * across the whole commit body, and the body then borrows <em>more</em> connections from the same source, because
 * {@code JdbcPersistenceProvider} opens one per statement group. That is nested acquisition from one bounded
 * resource, which is the textbook shape for a resource deadlock: every borrower holding its first connection
 * while waiting for a second one that only another borrower can release.
 */
final class BoundedPool implements DataSource {

    /** Raised when a borrow waits past the timeout — the observable form of pool exhaustion. */
    static final class PoolExhausted extends SQLTransientConnectionException {
        private static final long serialVersionUID = 1L;

        PoolExhausted(int size, long waitedMillis) {
            super("connection pool of " + size + " exhausted; waited " + waitedMillis + " ms");
        }
    }

    private final DataSource delegate;
    private final int size;
    private final long borrowTimeoutMillis;
    private final Semaphore permits;

    private final LongAdder borrows = new LongAdder();
    private final LongAdder waited = new LongAdder();       // borrows that did not get a permit immediately
    private final LongAdder timeouts = new LongAdder();
    private final AtomicLong maxWaitNanos = new AtomicLong();
    private final AtomicInteger inUse = new AtomicInteger();
    private final AtomicInteger peakInUse = new AtomicInteger();

    BoundedPool(DataSource delegate, int size, long borrowTimeoutMillis) {
        this.delegate = delegate;
        this.size = size;
        this.borrowTimeoutMillis = borrowTimeoutMillis;
        this.permits = new Semaphore(size, true); // fair: a starved borrower is a different finding from a full pool
    }

    int size() {
        return size;
    }

    long borrows() {
        return borrows.sum();
    }

    long waits() {
        return waited.sum();
    }

    long timeouts() {
        return timeouts.sum();
    }

    double maxWaitMillis() {
        return maxWaitNanos.get() / 1e6;
    }

    int peakInUse() {
        return peakInUse.get();
    }

    @Override
    public Connection getConnection() throws SQLException {
        borrows.increment();
        long start = System.nanoTime();
        boolean got;
        try {
            got = permits.tryAcquire(borrowTimeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SQLException("interrupted waiting for a connection", e);
        }
        long waitNanos = System.nanoTime() - start;
        if (waitNanos > 100_000) { // ignore the sub-0.1ms uncontended path, which is every borrow in a quiet run
            waited.increment();
            maxWaitNanos.accumulateAndGet(waitNanos, Math::max);
        }
        if (!got) {
            timeouts.increment();
            throw new PoolExhausted(size, TimeUnit.NANOSECONDS.toMillis(waitNanos));
        }
        int now = inUse.incrementAndGet();
        peakInUse.accumulateAndGet(now, Math::max);
        try {
            return guard(delegate.getConnection());
        } catch (SQLException | RuntimeException failedToOpen) {
            inUse.decrementAndGet();
            permits.release();
            throw failedToOpen;
        }
    }

    /**
     * Wraps the real connection so {@code close()} returns the permit exactly once.
     *
     * <p>Once, and not once per call: {@code close} on an already-closed connection is legal and a no-op, and a
     * wrapper that released a permit each time would hand out more permits than it owns and quietly remove the
     * bound this class exists to impose — turning a measurement of a pool of 8 into a measurement of no pool.
     */
    private Connection guard(Connection real) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, new InvocationHandler() {
                    private boolean released;

                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        if ("close".equals(method.getName()) && !released) {
                            released = true;
                            inUse.decrementAndGet();
                            permits.release();
                        }
                        try {
                            return method.invoke(real, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    }
                });
    }

    @Override public Connection getConnection(String username, String password) throws SQLException {
        return getConnection();
    }
    @Override public PrintWriter getLogWriter() throws SQLException { return delegate.getLogWriter(); }
    @Override public void setLogWriter(PrintWriter out) throws SQLException { delegate.setLogWriter(out); }
    @Override public void setLoginTimeout(int seconds) throws SQLException { delegate.setLoginTimeout(seconds); }
    @Override public int getLoginTimeout() throws SQLException { return delegate.getLoginTimeout(); }
    @Override public java.util.logging.Logger getParentLogger() { return java.util.logging.Logger.getGlobal(); }
    @Override public <T> T unwrap(Class<T> iface) throws SQLException { return delegate.unwrap(iface); }
    @Override public boolean isWrapperFor(Class<?> iface) throws SQLException { return delegate.isWrapperFor(iface); }
}
