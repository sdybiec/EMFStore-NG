package com.humanfactor.emf.repository.progress;

/**
 * The {@link WorkCounter} in effect on this thread (S-09, T-14.45).
 *
 * <p>Mirrors {@code TraceContext}: a thread-local source of truth plus a scope that restores the prior value on
 * close. The same shape for the same problem — something established at an edge has to be readable deep inside a
 * call chain that does not carry it as an argument.
 *
 * <h2>Why ambient here, when an argument is usually better</h2>
 *
 * <p>A counter is established by the caller of a checkout and needed by
 * {@code BinaryVersionCodec.readProject}, and between those two points are five layers that have no business
 * knowing about progress: {@code RepositoryService.checkout}, {@code VersioningEngine.resolve},
 * {@code baseStateOf}, {@code LazySnapshotReads.lazySnapshotAt} and the provider's blob read. Threading a
 * parameter through all of them would widen four public server APIs — two of them interfaces other
 * implementations satisfy — so that a progress bar can exist.
 *
 * <p>That is the trade this class makes, and it is the one {@code Tracer} already made in this very chain:
 * {@code RepositoryService.checkout} opens a span and the nesting is carried by {@code TraceContext}, not by
 * passing a span down. An ambient value hides the data flow, which is a real cost; a progress argument on
 * {@code LazySnapshotReads} is a worse one, because it makes every future implementor answer a question about
 * reporting they do not care about.
 *
 * <p><b>Where an argument is still available and preferred:</b> {@code VersionCodec.decode(projectId, data,
 * counter)} takes one explicitly. A direct caller — every test of the codec — passes it and never touches this
 * class. The ambient path exists only for the deep chain, and the codec's no-counter overload is the single
 * place that reads it.
 *
 * <h2>Threading, and why the embedded case is the only one this serves</h2>
 *
 * <p>Thread-scoped means it works exactly where the decode happens on the thread that entered the scope, which
 * is the in-process binding and nothing else. Over HTTP the decode is in another process and this is correctly
 * invisible there — which is the honest outcome rather than a limitation to be worked around: a bar driven from
 * bytes received would measure the 1.4–2.0% that S-09 identified as H2.
 *
 * <p>Nothing here is a cross-thread channel. A counter entered on one thread is not visible to work handed to
 * another, and a producer that hands its decode to a pool must pass the counter explicitly instead.
 */
public final class CurrentWork {

    private CurrentWork() {
    }

    private static final ThreadLocal<WorkCounter> CURRENT = new ThreadLocal<>();

    /** A scope that restores the prior counter on {@link #close()} (nesting-safe). */
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    /**
     * The counter in effect, or {@link WorkCounter#NONE} when none is.
     *
     * <p>{@code NONE} and never null, unlike {@code TraceContext.current()}, because the caller is a decode loop
     * rather than an edge: a null check in the one place this is read would be a branch that exists only to
     * express "nobody is watching", which {@code NONE} already expresses and which the producer then does not
     * have to remember.
     */
    public static WorkCounter current() {
        WorkCounter counter = CURRENT.get();
        return counter == null ? WorkCounter.NONE : counter;
    }

    /**
     * Makes {@code counter} the one in effect until the returned scope is closed.
     *
     * <p>Use with try-with-resources at the edge that owns the counter. The prior value is restored rather than
     * cleared, so a nested checkout inside a reported one does not leave the outer wait unreported.
     *
     * @param counter the counter, or null to run with nothing counting
     */
    public static Scope enter(WorkCounter counter) {
        WorkCounter prior = CURRENT.get();
        if (counter == null || counter == WorkCounter.NONE) {
            CURRENT.remove();
        } else {
            CURRENT.set(counter);
        }
        return () -> {
            if (prior == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(prior);
            }
        };
    }
}
