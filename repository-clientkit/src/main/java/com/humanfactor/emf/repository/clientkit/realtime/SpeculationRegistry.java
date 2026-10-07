package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * The client-side model of which peers are mid-edit and what their uncommitted edits currently look like
 * (offline-client spec §10.6) — one {@link SpeculativeShadow} per peer per project, driven by a
 * {@link SpeculationTransport}. This is the piece that was missing: the shadow's lifecycle was built and tested, and
 * nothing fed it.
 *
 * <p>It holds the one rule a per-shadow state machine cannot: <b>a stream with a gap in it is not shown.</b> A
 * {@link SpeculationFrame.Speculated} whose {@code seq} is not the successor of the last one accepted for that peer
 * drops the shadow instead of appending to it, because appending would paint a preview assembled from an incomplete
 * edit — plausible and wrong. The exception is {@code seq == 1}, which <em>is</em> a legitimate discontinuity: the peer
 * abandoned and started again, and the {@code abandoned} frame for the old stream may have been the frame that was
 * lost.
 *
 * <p>Thread-safe, because frames arrive on a transport thread while a UI reads. Nothing here is persisted, and nothing
 * here is authoritative: a preview exists only until its peer commits (when
 * {@link #reconcile reconcile} replaces it with what the server actually recorded), abandons, disconnects, or the
 * local connection drops.
 */
public final class SpeculationRegistry {

    private static final class Stream {
        final SpeculativeShadow shadow = new SpeculativeShadow();
        long lastSeq;
    }

    // projectId → origin username → that peer's in-flight stream
    private final Map<String, Map<String, Stream>> byProject = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<BiConsumer<String, String>> listeners = new CopyOnWriteArrayList<>();

    /**
     * Apply {@code origin}'s next speculative operations, or drop its shadow if {@code seq} says a frame was lost.
     *
     * @return {@code true} if the operations were applied, {@code false} if the gap dropped the shadow instead — so a
     *         caller can tell "the preview advanced" from "the preview is gone", which look the same in the listener.
     */
    public boolean speculated(String projectId, String origin, long seq, List<AbstractOperation> ops) {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(ops, "ops");
        Map<String, Stream> streams = byProject.computeIfAbsent(projectId, k -> new ConcurrentHashMap<>());
        boolean applied;
        synchronized (streams) {
            if (seq == 1) {
                // A fresh stream. Replace whatever was there: the peer abandoned and began again, and the abandon
                // frame may well have been the one that went missing.
                Stream fresh = new Stream();
                for (AbstractOperation op : ops) {
                    fresh.shadow.apply(op);
                }
                fresh.lastSeq = 1;
                streams.put(origin, fresh);
                applied = true;
            } else {
                Stream stream = streams.get(origin);
                if (stream == null || seq != stream.lastSeq + 1) {
                    // Either we never saw the start of this stream or a frame between then and now was lost. Showing
                    // the rest would be showing part of an edit as if it were the edit.
                    if (stream != null) {
                        stream.shadow.drop();
                        streams.remove(origin);
                    }
                    applied = false;
                } else {
                    for (AbstractOperation op : ops) {
                        stream.shadow.apply(op);
                    }
                    stream.lastSeq = seq;
                    applied = true;
                }
            }
        }
        fire(projectId, origin);
        return applied;
    }

    /** {@code origin} ended its edit: drop the preview with no trace. */
    public void abandoned(String projectId, String origin) {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(origin, "origin");
        Map<String, Stream> streams = byProject.get(projectId);
        if (streams == null) {
            return;
        }
        boolean changed;
        synchronized (streams) {
            Stream stream = streams.remove(origin);
            changed = stream != null;
            if (changed) {
                stream.shadow.drop();
            }
        }
        if (changed) {
            fire(projectId, origin);
        }
    }

    /**
     * {@code origin} committed: replace its speculation with the authoritative operations the server recorded
     * (offline-client spec §10.6's reconcile-on-commit), which may differ from what was previewed.
     *
     * <p>This is the only path that makes the preview honest in the long run — it bounds how far a shadow can have
     * drifted, including one that drifted because frames were lost before the gap rule noticed. It is driven from the
     * committed-change path (a version event, then {@code getChanges}), not from this channel: a client that could
     * declare its own speculation authoritative would be committing without the server.
     *
     * <p>The shadow is then removed from the registry, because the authoritative change is about to be applied for
     * real by the update path; leaving it as an overlay would render the same change twice. The list is returned so
     * the caller has the ops that replaced the preview without reaching back into a shadow that is gone.
     */
    public List<AbstractOperation> reconcile(String projectId, String origin, List<AbstractOperation> authoritative) {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(authoritative, "authoritative");
        Map<String, Stream> streams = byProject.get(projectId);
        if (streams == null) {
            return List.copyOf(authoritative);
        }
        boolean changed;
        List<AbstractOperation> reconciled;
        synchronized (streams) {
            Stream stream = streams.remove(origin);
            changed = stream != null;
            if (changed) {
                stream.shadow.reconcileOnCommit(authoritative);
                reconciled = stream.shadow.preview();
            } else {
                reconciled = List.copyOf(authoritative);
            }
        }
        if (changed) {
            fire(projectId, origin);
        }
        return reconciled;
    }

    /**
     * Drop every preview in a project — what a {@link SpeculationTransport.Sink#reset} does on reconnect, and what a
     * caller does when it stops trusting its view for any other reason.
     */
    public void dropAll(String projectId) {
        Objects.requireNonNull(projectId, "projectId");
        Map<String, Stream> streams = byProject.get(projectId);
        if (streams == null) {
            return;
        }
        List<String> dropped;
        synchronized (streams) {
            dropped = new ArrayList<>(streams.keySet());
            for (Stream stream : streams.values()) {
                stream.shadow.drop();
            }
            streams.clear();
        }
        for (String origin : dropped) {
            fire(projectId, origin);
        }
    }

    /** {@code origin}'s current preview operations in {@code projectId}, or empty if it has no live shadow. */
    public List<AbstractOperation> preview(String projectId, String origin) {
        Map<String, Stream> streams = byProject.get(Objects.requireNonNull(projectId, "projectId"));
        if (streams == null) {
            return List.of();
        }
        synchronized (streams) {
            Stream stream = streams.get(Objects.requireNonNull(origin, "origin"));
            return stream == null ? List.of() : stream.shadow.preview();
        }
    }

    /**
     * Every live preview in a project, by peer username, sorted — what a preview layer paints. A peer with no shadow
     * is absent rather than present-and-empty, so "nobody is mid-edit" and "someone is mid-edit with nothing to show"
     * stay distinguishable.
     */
    public Map<String, List<AbstractOperation>> previewsIn(String projectId) {
        Map<String, Stream> streams = byProject.get(Objects.requireNonNull(projectId, "projectId"));
        if (streams == null) {
            return Map.of();
        }
        Map<String, List<AbstractOperation>> previews = new TreeMap<>();
        synchronized (streams) {
            for (Map.Entry<String, Stream> entry : streams.entrySet()) {
                previews.put(entry.getKey(), entry.getValue().shadow.preview());
            }
        }
        return new LinkedHashMap<>(previews);
    }

    /** The state of {@code origin}'s shadow, or {@code null} if it has none. */
    public SpeculativeShadow.State stateOf(String projectId, String origin) {
        Map<String, Stream> streams = byProject.get(Objects.requireNonNull(projectId, "projectId"));
        if (streams == null) {
            return null;
        }
        synchronized (streams) {
            Stream stream = streams.get(Objects.requireNonNull(origin, "origin"));
            return stream == null ? null : stream.shadow.state();
        }
    }

    /** Subscribe to preview changes; the callback gets the projectId and the peer whose preview changed. */
    public AutoCloseable addListener(BiConsumer<String, String> listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
        return () -> listeners.remove(listener);
    }

    /** A {@link SpeculationTransport.Sink} that drives this registry for one project. */
    public SpeculationTransport.Sink sinkFor(String projectId) {
        Objects.requireNonNull(projectId, "projectId");
        return new SpeculationTransport.Sink() {
            @Override
            public void speculated(String origin, long seq, List<AbstractOperation> ops) {
                SpeculationRegistry.this.speculated(projectId, origin, seq, ops);
            }

            @Override
            public void abandoned(String origin) {
                SpeculationRegistry.this.abandoned(projectId, origin);
            }

            @Override
            public void reset() {
                SpeculationRegistry.this.dropAll(projectId);
            }
        };
    }

    private void fire(String projectId, String origin) {
        for (BiConsumer<String, String> listener : listeners) {
            try {
                listener.accept(projectId, origin);
            } catch (RuntimeException listenerFailed) {
                // advisory only — a listener must never break frame delivery
            }
        }
    }
}
