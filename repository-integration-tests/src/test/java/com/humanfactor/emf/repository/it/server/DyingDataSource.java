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
import java.util.logging.Logger;

/**
 * A {@link DataSource} that stops working after the <em>n</em>th statement execution — a server node dying, not a
 * query failing.
 *
 * <h2>What this reaches that killing a client cannot</h2>
 * The torture harness's fault axes all live on the client: an actor closes its space, or loses power partway
 * through its own durable writes. The fleet tier ({@code JdbcTortureRunner}) spreads those actors across separate
 * {@code RepositoryService} nodes over one shared database, and until now every one of those nodes was immortal.
 * That leaves the interesting half of a distributed system untested — a node stops mid-commit, and the questions
 * are whether what it half-wrote is legible to its neighbours, whether the coordinator's mutex comes back, and
 * whether the work is recoverable or silently gone.
 *
 * <p>A node's whole database access is one seam, which is why this is a {@code DataSource} rather than a hook in
 * the provider: a node has a persistence provider, a commit coordinator, a token store and a lock store, and all
 * four reach the database through the same source. Failing the source fails all of them at once, which is what a
 * process ending actually does. Failing only one of them would be a fault no machine can produce.
 *
 * <h2>Why a proxy</h2>
 * {@link Connection} and {@link PreparedStatement} are large interfaces whose methods are almost all irrelevant
 * here; hand-implementing them would be a hundred lines of delegation in which the three that matter could hide. A
 * {@link Proxy} forwards everything and needs code only for the exceptions — which is the same reason the
 * production code has no seam for this and the test has to make one.
 *
 * <h2>What "after the nth execution" means</h2>
 * Counted are the calls that actually reach the database: {@code execute}, {@code executeUpdate},
 * {@code executeQuery}, {@code executeBatch}. Execution <em>n</em> reaches it and execution <em>n+1</em> never
 * will, so arming at 1 kills the node immediately after its first statement. Once dead it stays dead — every later
 * call throws, {@code getConnection} included — because a process that recovered would model something else.
 * {@code close} is deliberately still allowed through, so H2 reclaims the connection: a real dead process needs no
 * close, a test pretending to be one does.
 */
public final class DyingDataSource implements DataSource {

    /** What the node's database access throws once it has died. */
    public static final class NodeDied extends SQLException {

        private static final long serialVersionUID = 1L;

        NodeDied(int afterStatements) {
            super("simulated node death after " + afterStatements + " statement execution(s)");
        }
    }

    private final DataSource delegate;
    private int failAfter; // 0 = disarmed
    private int executions;
    private boolean dead;

    public DyingDataSource(DataSource delegate) {
        this.delegate = delegate;
    }

    /**
     * Arms the death for the {@code executionsFromNow}-th statement execution counted from this moment.
     *
     * <p>Arming separately, rather than at construction, for the same reason the client-side fault does: building a
     * node runs the schema bootstrap, which is a burst of statements, so a source armed at construction spends its
     * fault on the fixture. Build the fleet disarmed, arm immediately before the call being tortured.
     */
    public void arm(int executionsFromNow) {
        this.failAfter = executionsFromNow;
        this.executions = 0;
        this.dead = false;
    }

    /** Whether the node actually died — so a test can assert it reached the window rather than missing it. */
    public boolean died() {
        return dead;
    }

    /** How many statements executed; what a test scans when it does not know the sequence length. */
    public int executions() {
        return executions;
    }

    @Override
    public Connection getConnection() throws SQLException {
        if (dead) {
            throw new NodeDied(failAfter);
        }
        return wrap(delegate.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        if (dead) {
            throw new NodeDied(failAfter);
        }
        return wrap(delegate.getConnection(username, password));
    }

    private Connection wrap(Connection connection) {
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {Connection.class}, new Watching(connection));
    }

    /** Forwards every call, counting the ones that reach the database and refusing all of them once dead. */
    private final class Watching implements InvocationHandler {

        private final Object target;

        Watching(Object target) {
            this.target = target;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("close".equals(name)) {
                return method.invoke(target, args); // let the driver reclaim it even after the node is gone
            }
            if (dead) {
                throw new NodeDied(failAfter);
            }
            if (isExecution(name)) {
                executions++;
                if (failAfter > 0 && executions >= failAfter) {
                    // The statement runs first and the node dies after it, so the death lands BETWEEN two
                    // statements — which is the whole point, since that is where a half-written commit lives.
                    Object result = invokeAndUnwrap(method, args);
                    dead = true;
                    throw new NodeDied(failAfter);
                }
            }
            Object result = invokeAndUnwrap(method, args);
            return result instanceof Statement || result instanceof PreparedStatement
                    ? Proxy.newProxyInstance(getClass().getClassLoader(),
                            new Class<?>[] {interfaceOf(method.getReturnType())}, new Watching(result))
                    : result;
        }

        private Object invokeAndUnwrap(Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause(); // the driver's own exception, not a reflection wrapper around it
            }
        }

        private boolean isExecution(String name) {
            return "execute".equals(name) || "executeUpdate".equals(name)
                    || "executeQuery".equals(name) || "executeBatch".equals(name)
                    || "executeLargeUpdate".equals(name);
        }

        /** The declared return type, which for the JDBC factory methods is already the interface to proxy. */
        private Class<?> interfaceOf(Class<?> returnType) {
            return returnType;
        }
    }

    // ---- uninteresting DataSource surface, forwarded ---------------------------------------------------------

    @Override public PrintWriter getLogWriter() throws SQLException {
        return delegate.getLogWriter();
    }

    @Override public void setLogWriter(PrintWriter out) throws SQLException {
        delegate.setLogWriter(out);
    }

    @Override public void setLoginTimeout(int seconds) throws SQLException {
        delegate.setLoginTimeout(seconds);
    }

    @Override public int getLoginTimeout() throws SQLException {
        return delegate.getLoginTimeout();
    }

    @Override public Logger getParentLogger() {
        return Logger.getLogger("dying-datasource");
    }

    @Override public <T> T unwrap(Class<T> iface) throws SQLException {
        return delegate.unwrap(iface);
    }

    @Override public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return delegate.isWrapperFor(iface);
    }
}
