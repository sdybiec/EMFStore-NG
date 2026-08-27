package com.humanfactor.emf.repository.clientkit.projection;

import com.humanfactor.emf.repository.model.Project;

import java.util.function.Function;

/**
 * Runs a function against a replica under whatever discipline protects it. {@link GuardedReplica} is the
 * implementation; this interface exists so that something which derives from a replica <em>on its own thread</em>
 * — {@link BufferedProjection} is the reason it was extracted — cannot be built without being handed the guard.
 *
 * <p>A {@link ProjectionCache} advanced by a follower never needs this: it is called under the write lock and read
 * under the read lock, so the guarding is done for it. A projection that goes off and reads the replica by itself
 * is the exception, and taking the guard as a constructor parameter is what makes it impossible to write that
 * class without one.
 */
public interface ReadGuard {

    /**
     * A guard that guards nothing: it runs the query straight against {@code replica}.
     *
     * <p>Named to be awkward, because it is only correct where nothing else touches the replica concurrently — a
     * single-threaded tool, or a test. Handing this to a projection that a live follower is advancing is the race
     * {@link ReadGuard} exists to prevent, and it will not fail loudly; it will read a half-applied model.
     *
     * <p>It exists because {@code ReadGuard} declares a generic method and so cannot be written as a lambda. The
     * alternative is every caller writing the same anonymous class, which is no safer and reads as though some
     * thought went into it.
     */
    static ReadGuard unguarded(Project replica) {
        java.util.Objects.requireNonNull(replica, "replica");
        return new ReadGuard() {
            @Override
            public <T> T read(Function<Project, T> query) {
                return query.apply(replica);
            }
        };
    }

    /**
     * Runs {@code query} against the replica with concurrent mutation excluded. Whatever the query reads is a
     * consistent snapshot for its duration; whatever it costs is charged to the applier as staleness rather than
     * to other readers as a stall — with one exception worth knowing, documented on
     * {@link BufferedProjection}.
     */
    <T> T read(Function<Project, T> query);
}
