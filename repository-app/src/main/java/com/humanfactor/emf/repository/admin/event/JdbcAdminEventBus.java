package com.humanfactor.emf.repository.admin.event;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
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
 * Fleet-wide {@link AdminEventBus} backed by a shared database (design note admin-operator-ui / realtime-pubsub):
 * an action on <b>any</b> node reaches consoles on <b>every</b> node. {@link #publish} appends the event to a
 * shared {@code admin_events} table; each node runs a <b>tail poller</b> that reads rows newer than it has seen
 * and fans them to its local subscribers (the open SSE streams). This drops in behind the {@link AdminEventBus}
 * interface with no change to the publishers or the SSE endpoint — the per-node {@code InMemoryAdminEventBus}
 * becomes fleet-wide just by swapping the implementation.
 *
 * <p><b>Best-effort, by design.</b> An event is a hint, not the truth — a console re-pulls authoritative state
 * on receipt — so the tail is deliberately simple: it advances past the highest seq it has read. A row whose
 * transaction commits out of seq order can be skipped, but the next event (and the console's re-pull) reconcile
 * it; correctness never depends on delivery. The publishing node also receives its own event via the tail, so
 * every node follows one uniform path (at most one poll interval of latency).
 *
 * <p>The table is bounded by a retention window: the poller prunes rows older than {@code retentionMillis}.
 */
public final class JdbcAdminEventBus implements AdminEventBus, AutoCloseable {

    private final DataSource dataSource;
    private final long retentionMillis;
    private final LongSupplier clock;
    private final List<Consumer<AdminEvent>> listeners = new CopyOnWriteArrayList<>();
    private final AtomicLong lastSeq = new AtomicLong();
    private final ScheduledExecutorService poller;

    public JdbcAdminEventBus(DataSource dataSource) {
        this(dataSource, 500, 24 * 60 * 60 * 1000L, System::currentTimeMillis);
    }

    /**
     * @param pollMillis      tail poll interval (delivery latency ceiling)
     * @param retentionMillis rows older than this are pruned
     * @param clock           wall-clock supplier (for {@code created_at} and pruning)
     */
    public JdbcAdminEventBus(DataSource dataSource, long pollMillis, long retentionMillis, LongSupplier clock) {
        this.dataSource = dataSource;
        this.retentionMillis = retentionMillis;
        this.clock = clock;
        exec("CREATE TABLE IF NOT EXISTS admin_events (seq BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "kind VARCHAR, action VARCHAR, target VARCHAR, created_at BIGINT)");
        this.lastSeq.set(currentMaxSeq()); // tail only NEW events, never replay history on start
        AtomicInteger n = new AtomicInteger();
        this.poller = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "vellum-admin-eventtail-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        this.poller.scheduleWithFixedDelay(this::tail, pollMillis, pollMillis, TimeUnit.MILLISECONDS);
    }

    @Override
    public void publish(AdminEvent event) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO admin_events (kind, action, target, created_at) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, event.kind());
            ps.setString(2, event.action());
            ps.setString(3, event.target());
            ps.setLong(4, clock.getAsLong());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc admin-event publish failed", e);
        }
    }

    @Override
    public Subscription subscribe(Consumer<AdminEvent> listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    /** Reads events newer than the last seen and fans them to local subscribers; prunes the retention tail. */
    void tail() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT seq, kind, action, target FROM admin_events WHERE seq > ? ORDER BY seq")) {
            ps.setLong(1, lastSeq.get());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long seq = rs.getLong(1);
                    AdminEvent event = new AdminEvent(rs.getString(2), rs.getString(3), rs.getString(4));
                    deliver(event);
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

    private void deliver(AdminEvent event) {
        for (Consumer<AdminEvent> listener : listeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException ignored) {
                // A misbehaving subscriber must not block delivery to the rest.
            }
        }
    }

    private void prune(Connection c) throws SQLException {
        if (retentionMillis <= 0) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM admin_events WHERE created_at < ?")) {
            ps.setLong(1, clock.getAsLong() - retentionMillis);
            ps.executeUpdate();
        }
    }

    private long currentMaxSeq() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT COALESCE(MAX(seq), 0) FROM admin_events");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0;
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc admin-event init failed", e);
        }
    }

    private void exec(String ddl) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(ddl)) {
            ps.execute();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc admin-event store DDL failed", e);
        }
    }

    /** Stops the tail poller. */
    @Override
    public void close() {
        poller.shutdownNow();
    }
}
