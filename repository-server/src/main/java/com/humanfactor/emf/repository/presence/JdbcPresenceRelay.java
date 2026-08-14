package com.humanfactor.emf.repository.presence;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Fleet-wide {@link PresenceRelay} backed by a shared database (design note {@code presence-websocket-channel.md},
 * fleet fan-out): a presence change on <b>any</b> node reaches the hubs on <b>every</b> node, so a user connected to
 * one node is visible to peers connected to another. {@link #publish} appends the update to a shared
 * {@code presence_updates} table; each node runs a <b>tail poller</b> that reads rows newer than it has seen and fans
 * them to its local subscriber (its {@link PresenceHub}). This is the exact shape of {@code JdbcAdminEventBus}, and it
 * drops in behind the {@link PresenceRelay} interface with no change to the hub — the single-node
 * {@link PresenceRelay#none()} becomes fleet-wide just by swapping the implementation.
 *
 * <p><b>Best-effort, by design.</b> Presence is ephemeral and advisory: there is nothing durable to reconcile against,
 * so the tail is deliberately simple — it advances past the highest seq it has read, and a row committed out of seq
 * order can be skipped (the next PRESENT republish, driven by the client heartbeat, and the TTL heal it). The
 * publishing node also receives its own rows via the tail and filters them by {@code origin}, so every node follows
 * one uniform path (at most one poll interval of latency).
 *
 * <p>The table is bounded by a retention window: the poller prunes rows older than {@code retentionMillis}. Presence
 * rows are short-lived hints, so the default retention is minutes, not the day an audit-style bus keeps.
 */
public final class JdbcPresenceRelay implements PresenceRelay, AutoCloseable {

    private final DataSource dataSource;
    private final long retentionMillis;
    private final LongSupplier clock;
    private final List<Consumer<PresenceUpdate>> listeners = new CopyOnWriteArrayList<>();
    private final AtomicLong lastSeq = new AtomicLong();
    private final ScheduledExecutorService poller;

    /** A relay tailing every second, keeping 5 minutes of rows, on the wall clock. */
    public JdbcPresenceRelay(DataSource dataSource) {
        this(dataSource, 1000, 5 * 60 * 1000L, System::currentTimeMillis);
    }

    /**
     * @param pollMillis      tail poll interval (delivery latency ceiling)
     * @param retentionMillis rows older than this are pruned
     * @param clock           wall-clock supplier (for {@code created_at} and pruning)
     */
    public JdbcPresenceRelay(DataSource dataSource, long pollMillis, long retentionMillis, LongSupplier clock) {
        this.dataSource = dataSource;
        this.retentionMillis = retentionMillis;
        this.clock = clock;
        exec("CREATE TABLE IF NOT EXISTS presence_updates (seq BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "origin VARCHAR, project VARCHAR, kind VARCHAR, username VARCHAR, structure_node VARCHAR, "
                + "since_millis BIGINT, created_at BIGINT)");
        this.lastSeq.set(currentMaxSeq()); // tail only NEW updates, never replay history on start
        AtomicInteger n = new AtomicInteger();
        this.poller = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "vellum-presence-relaytail-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        this.poller.scheduleWithFixedDelay(this::tail, pollMillis, pollMillis, TimeUnit.MILLISECONDS);
    }

    @Override
    public void publish(PresenceUpdate update) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO presence_updates (origin, project, kind, username, structure_node, since_millis, "
                             + "created_at) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, update.origin());
            ps.setString(2, update.projectId());
            ps.setString(3, update.kind().name());
            ps.setString(4, update.username());
            ps.setString(5, update.structureNode());
            if (update.since() != null) {
                ps.setLong(6, update.since().toEpochMilli());
            } else {
                ps.setNull(6, java.sql.Types.BIGINT);
            }
            ps.setLong(7, clock.getAsLong());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc presence publish failed", e);
        }
    }

    @Override
    public Subscription subscribe(Consumer<PresenceUpdate> listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    /** Reads updates newer than the last seen and fans them to local subscribers; prunes the retention tail. */
    void tail() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT seq, origin, project, kind, username, structure_node, since_millis "
                             + "FROM presence_updates WHERE seq > ? ORDER BY seq")) {
            ps.setLong(1, lastSeq.get());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long seq = rs.getLong(1);
                    deliver(read(rs));
                    if (seq > lastSeq.get()) {
                        lastSeq.set(seq);
                    }
                }
            }
            prune(c);
        } catch (SQLException | RuntimeException ignored) {
            // A transient DB blip must not kill the poller; the next tick retries.
        }
    }

    private static PresenceUpdate read(ResultSet rs) throws SQLException {
        PresenceUpdate.Kind kind = PresenceUpdate.Kind.valueOf(rs.getString(4));
        long sinceMillis = rs.getLong(7);
        Instant since = rs.wasNull() ? null : Instant.ofEpochMilli(sinceMillis);
        return new PresenceUpdate(rs.getString(2), rs.getString(3), kind, rs.getString(5), rs.getString(6), since);
    }

    private void deliver(PresenceUpdate update) {
        for (Consumer<PresenceUpdate> listener : listeners) {
            try {
                listener.accept(update);
            } catch (RuntimeException ignored) {
                // A misbehaving subscriber must not block delivery to the rest.
            }
        }
    }

    private void prune(Connection c) throws SQLException {
        if (retentionMillis <= 0) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM presence_updates WHERE created_at < ?")) {
            ps.setLong(1, clock.getAsLong() - retentionMillis);
            ps.executeUpdate();
        }
    }

    private long currentMaxSeq() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT COALESCE(MAX(seq), 0) FROM presence_updates");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0;
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc presence init failed", e);
        }
    }

    private void exec(String ddl) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(ddl)) {
            ps.execute();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc presence store DDL failed", e);
        }
    }

    /** Stops the tail poller. */
    @Override
    public void close() {
        poller.shutdownNow();
    }
}
