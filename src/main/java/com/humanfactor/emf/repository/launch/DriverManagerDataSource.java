package com.humanfactor.emf.repository.launch;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * A minimal {@link DataSource} over {@link DriverManager} — a URL, an optional user and password, and nothing
 * else. It lets the {@link ServerLauncher} accept any JDBC URL whose driver is on the classpath (H2, Postgres,
 * …) without the main artifact depending on a specific driver or a connection-pool library. Every
 * {@link #getConnection()} opens a fresh connection; the JDBC stores layered on top ({@code
 * JdbcPersistenceProvider}, {@code JdbcIdentityQuota}, …) already open and close a short-lived connection per
 * operation, so this is correct, if unpooled.
 *
 * <p>For a real deployment, front this with a pooling {@code DataSource} (HikariCP, the app server's pool) —
 * the launcher takes any {@code DataSource}, so swapping it in is a one-line change.
 */
final class DriverManagerDataSource implements DataSource {

    private final String url;
    private final String user;
    private final String password;
    private PrintWriter logWriter;
    private int loginTimeoutSeconds;

    DriverManagerDataSource(String url, String user, String password) {
        this.url = url;
        this.user = user;
        this.password = password;
    }

    @Override
    public Connection getConnection() throws SQLException {
        if (user == null) {
            return DriverManager.getConnection(url);
        }
        return DriverManager.getConnection(url, user, password);
    }

    @Override
    public Connection getConnection(String username, String pass) throws SQLException {
        Properties props = new Properties();
        if (username != null) {
            props.setProperty("user", username);
        }
        if (pass != null) {
            props.setProperty("password", pass);
        }
        return DriverManager.getConnection(url, props);
    }

    @Override
    public PrintWriter getLogWriter() {
        return logWriter;
    }

    @Override
    public void setLogWriter(PrintWriter out) {
        this.logWriter = out;
    }

    @Override
    public void setLoginTimeout(int seconds) {
        this.loginTimeoutSeconds = seconds;
    }

    @Override
    public int getLoginTimeout() {
        return loginTimeoutSeconds;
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
        throw new SQLException("not a wrapper for " + iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface.isInstance(this);
    }
}
