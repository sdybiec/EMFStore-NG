package com.humanfactor.emf.repository.it.server;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.LongAdder;

/**
 * Adds a fixed one-way delay to every statement round trip, so "what does network latency cost?" becomes a
 * sweepable parameter rather than a property of wherever the database happens to be.
 *
 * <h2>Why injected rather than real</h2>
 * A database on loopback answers in tens of microseconds, which is not a deployment — it is the absence of one.
 * Real latency could be had with {@code tc qdisc}, but that needs privileges a test should not want and gives one
 * number rather than a curve. Injecting it here makes latency an axis, which is what the question needs: not "is
 * Postgres slower than H2" but "how does this design behave as the database moves further away".
 *
 * <p>The delay is applied around statement execution, <b>inside</b> the connection's lifetime, which is the part
 * that matters for the pool. A slow query holds its connection for the whole round trip, so latency and pool
 * occupancy are the same phenomenon seen from two sides — which is precisely the interaction the earlier sweeps
 * could not exercise against an in-memory database that answered instantly.
 *
 * <p>Composition order is therefore load-bearing: {@code BoundedPool(LatentDataSource(real))}, so a borrowed
 * connection is held across the delay. Wrapping the other way would make the pool see instant statements and
 * measure nothing.
 *
 * <h2>What it does not model</h2>
 * A constant delay, not a distribution — no jitter, no loss, no head-of-line blocking, no TCP slow start. Those
 * would each add realism and also add a second variable to a measurement whose point is the first one. Reported
 * as a floor on the cost of distance, not as a simulation of a particular network.
 */
final class LatentDataSource implements DataSource {

    private final DataSource delegate;
    private final long delayMicros;
    private final LongAdder roundTrips = new LongAdder();

    LatentDataSource(DataSource delegate, long delayMicros) {
        this.delegate = delegate;
        this.delayMicros = delayMicros;
    }

    /** Statement round trips that paid the delay — the multiplier latency is applied to, and worth reporting. */
    long roundTrips() {
        return roundTrips.sum();
    }

    private void pause() {
        if (delayMicros <= 0) {
            return;
        }
        roundTrips.increment();
        // Busy-wait rather than sleep: at the sub-millisecond delays that matter here, Thread.sleep's scheduling
        // granularity is larger than the delay being injected, so it would quantise every latency in the sweep up
        // to the same value and the curve would be flat for reasons that have nothing to do with the subject.
        long until = System.nanoTime() + delayMicros * 1_000;
        while (System.nanoTime() < until) {
            Thread.onSpinWait();
        }
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrap(delegate.getConnection());
    }

    /**
     * Wraps a connection so every statement it creates pays the delay on execution.
     *
     * <p>{@code commit} and {@code rollback} pay it too: they are round trips to the server like any other, and
     * the commit latch's transaction ends with one, so excluding them would understate the time a coordinator
     * connection is held by exactly the call that releases it.
     */
    private Connection wrap(Connection real) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    Object result = invoke(real, method, args);
                    String name = method.getName();
                    if ("commit".equals(name) || "rollback".equals(name)) {
                        pause();
                    }
                    if (result instanceof PreparedStatement ps) {
                        return wrapStatement(ps, PreparedStatement.class);
                    }
                    if (result instanceof Statement st) {
                        return wrapStatement(st, Statement.class);
                    }
                    return result;
                });
    }

    private <T> Object wrapStatement(T real, Class<T> type) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getName().startsWith("execute")) {
                pause();
            }
            return invoke(real, method, args);
        };
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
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
