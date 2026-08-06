package com.humanfactor.emf.repository.launch;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.logging.Logger;

/**
 * A minimal, dependency-free connection pool over a physical-connection {@link DataSource} — so the
 * {@link ServerLauncher} can reuse connections instead of opening one per operation, without the main artifact
 * depending on a pooling library (HikariCP, DBCP). It keeps the project's "{@code java.sql} only, no vendor
 * lock-in" posture, the same reasoning behind {@link DriverManagerDataSource}; a deployment that wants a
 * battle-tested pool still hands its own {@code DataSource} to {@code ServerLauncher.launch(config, ds)}.
 *
 * <p>Bounded at {@code maxSize} live connections. {@link #getConnection()} hands back a proxy whose
 * {@code close()} <b>returns the connection to the pool</b> rather than closing it — transparent to the JDBC
 * stores, which already borrow-and-close per operation. A returned connection is reset (any open transaction
 * rolled back, {@code autoCommit} restored) so the next borrower gets a clean one, and validated on reuse so a
 * connection the database dropped is discarded rather than handed out. When all {@code maxSize} are checked
 * out, a borrow blocks up to {@code borrowTimeoutMillis} for one to come back. {@link #close()} shuts the pool
 * and closes idle connections; those still checked out close when returned.
 */
final class PooledDataSource implements DataSource, AutoCloseable {

    private final DataSource factory;         // opens physical connections
    private final int maxSize;
    private final long borrowTimeoutMillis;

    private final Deque<Connection> idle = new ArrayDeque<>();
    private int leased;                        // physical connections currently checked out
    private boolean closed;

    PooledDataSource(DataSource factory, int maxSize, long borrowTimeoutMillis) {
        if (maxSize < 1) {
            throw new IllegalArgumentException("maxSize must be >= 1: " + maxSize);
        }
        this.factory = factory;
        this.maxSize = maxSize;
        this.borrowTimeoutMillis = borrowTimeoutMillis;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrap(acquire());
    }

    private Connection acquire() throws SQLException {
        long deadline = System.currentTimeMillis() + borrowTimeoutMillis;
        while (true) {
            boolean openNew = false;
            Connection reused = null;
            synchronized (this) {
                while (true) {
                    if (closed) {
                        throw new SQLException("connection pool is closed");
                    }
                    reused = idle.pollFirst();
                    if (reused != null) {
                        leased++;
                        break;
                    }
                    if (leased < maxSize) {
                        leased++;
                        openNew = true;
                        break;
                    }
                    long remaining = deadline - System.currentTimeMillis();
                    if (remaining <= 0) {
                        throw new SQLException("timed out after " + borrowTimeoutMillis
                                + "ms waiting for a pooled connection (all " + maxSize + " in use)");
                    }
                    try {
                        wait(remaining);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new SQLException("interrupted waiting for a pooled connection", e);
                    }
                }
            }
            // Physical I/O (open / validate) runs OUTSIDE the lock so it never stalls other borrowers.
            if (openNew) {
                try {
                    return factory.getConnection();
                } catch (SQLException e) {
                    undoLease();
                    throw e;
                }
            }
            if (isValid(reused)) {
                return reused;
            }
            undoLease();            // the database dropped it — discard and try again
            closeQuietly(reused);
        }
    }

    private synchronized void undoLease() {
        leased--;
        notifyAll();
    }

    private void release(Connection physical) {
        boolean reusable = reset(physical);
        boolean discard;
        synchronized (this) {
            leased--;
            discard = closed || !reusable;
            if (!discard) {
                idle.addFirst(physical);
            }
            notifyAll();
        }
        if (discard) {
            closeQuietly(physical);
        }
    }

    /** Restores a returned connection to a clean state; false if it cannot be reused (broken). */
    private static boolean reset(Connection physical) {
        try {
            if (!physical.getAutoCommit()) {
                physical.rollback();           // abandon any transaction the borrower left open
                physical.setAutoCommit(true);
            }
            physical.clearWarnings();
            return true;
        } catch (SQLException broken) {
            return false;
        }
    }

    private static boolean isValid(Connection c) {
        try {
            return c.isValid(2);
        } catch (SQLException e) {
            return false;
        }
    }

    private static void closeQuietly(Connection c) {
        try {
            c.close();
        } catch (SQLException ignored) {
            // discarding a connection we no longer track — nothing to do
        }
    }

    @Override
    public void close() {
        Deque<Connection> toClose;
        synchronized (this) {
            closed = true;
            toClose = new ArrayDeque<>(idle);
            idle.clear();
            notifyAll();
        }
        toClose.forEach(PooledDataSource::closeQuietly);
    }

    // ---- test/introspection accessors ------------------------------------------

    synchronized int leased() {
        return leased;
    }

    synchronized int idleCount() {
        return idle.size();
    }

    // ---- the borrowed-connection proxy -----------------------------------------

    private Connection wrap(Connection physical) {
        return (Connection) Proxy.newProxyInstance(
                PooledDataSource.class.getClassLoader(), new Class<?>[] {Connection.class},
                new PooledHandle(physical));
    }

    /** Delegates every call to the physical connection, except {@code close()} which returns it to the pool. */
    private final class PooledHandle implements InvocationHandler {
        private final Connection physical;
        private boolean returned;

        PooledHandle(Connection physical) {
            this.physical = physical;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "close":
                    if (!returned) {
                        returned = true;
                        release(physical);
                    }
                    return null;
                case "isClosed":
                    return returned || physical.isClosed();
                default:
                    if (returned) {
                        throw new SQLException("connection has been returned to the pool");
                    }
                    try {
                        return method.invoke(physical, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
            }
        }
    }

    // ---- DataSource boilerplate ------------------------------------------------

    @Override
    public Connection getConnection(String username, String password) {
        throw new UnsupportedOperationException("pooled datasource uses its configured credentials");
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return factory.getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        factory.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        factory.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return factory.getLoginTimeout();
    }

    @Override
    public Logger getParentLogger() {
        return Logger.getLogger(Logger.GLOBAL_LOGGER_NAME);
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        return factory.unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || factory.isWrapperFor(iface);
    }
}
