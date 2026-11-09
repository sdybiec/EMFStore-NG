package com.vellum.ui.host;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * One read in the air for a view, and nothing lost behind it.
 *
 * <h2>Why this is not the RCP kit's {@code ViewRefresh}</h2>
 *
 * {@code ViewRefresh} supersedes: every call starts a read, and an answer a newer read has overtaken is
 * dropped rather than painted. That is right when the reads are occasional and the question is "what is
 * selected now" — a selection change, a part opening, an auto-update event.
 *
 * <p>It is wrong when something <b>drives</b> the view. A caller on a clock asks ten times a second, and
 * superseding answers that with ten round trips, nine of whose answers are discarded <em>after</em> costing
 * what they cost. Dropping a superseded answer is not the same as never having started the read, and that
 * difference is the whole of this class.
 *
 * <p>So the contract is <b>bounded</b> rather than superseding:
 *
 * <ol>
 *   <li><b>One read at a time, per key.</b> A read starts only when the key differs from the one showing, so
 *       a driver repeating a key costs nothing.
 *   <li><b>One read in the air, and nothing lost behind it.</b> A key that changes mid-read is remembered,
 *       not started; when the running read lands, the remembered one begins. Several changes during one read
 *       <b>coalesce</b>, because only the newest was ever wanted.
 *   <li><b>A view that has gone renders nothing.</b> {@code alive} is asked before scheduling and again when
 *       the answer lands, because both are reachable and the second is the one that matters.
 *   <li><b>A stale answer comes off at once, not when its replacement lands.</b> The moment the key changes,
 *       what is showing belongs to a key nobody asked about, so it is cleared and {@code nothing} is rendered
 *       immediately — rather than left up for however long the next read takes, which through a busy library
 *       can be seconds.
 * </ol>
 *
 * <p><b>Rule 4 is the one that was learned rather than designed</b>, and it came from the embedder: their
 * lyrics pane held the <em>previous</em> track's words while the next track's read was in the air, which is
 * worse than an empty pane because it is wrong rather than absent, and it reads as correct. The first draft of
 * this class did not have the rule and would have given it back to them. A view showing stale data under a
 * current label is the failure worth preventing by default; a caller that would genuinely rather keep the old
 * answer visible has to say so, and none has asked.
 *
 * <h2>Why it is here and not in the RCP kit (ADR 0004), and not in the client kit either (ADR 0020 step 6)</h2>
 *
 * <p>Every rule above is about <b>sequencing</b>, and none of them mentions a widget. The first draft of this
 * class took an SWT {@code Control} and lived in {@code com.vellum.rcp.ui}, which made it untestable without
 * a display — and would have made {@code mvn verify} at the repository root need one, breaking the invariant
 * that the default reactor resolves no target platform and opens no window.
 *
 * <p>ADR 0004 already decided the first half of that: the SWT-free view-models were promoted out of the RCP
 * aggregator into the client kit *"so non-RCP offline clients can reuse them"*. A state machine over a
 * {@link UiExecutor} and a {@link BooleanSupplier} is that, and the RCP kit holds the three lines that bind it
 * to a {@code Control} and a {@code Display}. The CLI and the web client can drive it too, which is the
 * dividend ADR 0004 said this split pays.
 *
 * <p>It then moved <b>again</b>, out of {@code com.humanfactor.emf.repository.clientkit.host} and into this
 * bundle, and the second move is the one the embedder below forced. Being SWT-free was not enough to be
 * adoptable: their architecture rule — in bytecode and again in a source sweep — permits the name
 * {@code com.humanfactor.emf.repository..} in exactly the two of their packages that own persistence and
 * migration. So the class they could not reach was unreachable for its <em>package name</em>, not for anything
 * it depends on. This class is the newer of the two moved types and the only one that moved outright: it was
 * added after the last release, so there is no old name to keep working, and there is no shim for it.
 *
 * <h2>Where it came from</h2>
 *
 * <p>An embedder of this SDK built it independently, because superseding could not be driven from a beat:
 * their player bar reads a waveform per track and their lyrics pane reads words per track, both at 10 Hz, and
 * both needed exactly these three rules. It is here rather than there because the reasoning is about this
 * project's threading contract and not about anybody's domain, which is ADR 0020's test for membership.
 *
 * <h2>What may be read through here</h2>
 *
 * <p><b>A read, not a write.</b> {@code read} runs off the loop, so it must not mutate the project model:
 * the single-writer contract serializes mutation with editing on the loop, and this is the other side of it.
 *
 * @param <K> what identifies the thing being read — a track id, a project id, whatever the driver changes
 * @param <T> the answer
 */
public final class OneReadAtATime<K, T> {

    /**
     * Where the read runs — off the loop, however the host prefers.
     *
     * <p>A seam rather than a thread or a {@code Job}, for {@link UiExecutor}'s reason read in the other
     * direction: a test passes {@code Runnable::run} and the whole machine becomes deterministic, which is
     * what a state machine with three interacting rules needs if its rules are to be asserted rather than
     * described.
     */
    public interface Worker {

        /** Runs {@code read} somewhere other than the loop. */
        void run(Runnable read);
    }

    private final Function<K, T> read;
    private final T nothing;
    private final Worker worker;
    private final UiExecutor ui;
    private final BooleanSupplier alive;

    /** The key whose answer is showing, or null before the first one lands. */
    private K showing;

    /** The answer showing, cached rather than re-read — see {@link #showing()}. */
    private T showingValue;

    /** The key most recently asked for, which a finished read compares itself against. */
    private K wanted;

    /** The key being read right now, or null when nothing is in the air. */
    private K reading;

    /**
     * @param read    the question, keyed. Runs on {@code worker}, so it must touch neither the model nor a widget
     * @param nothing what a null key answers — an empty view, rather than a read of nothing
     * @param alive   whether there is still anything to render into. A widget binding asks its control
     */
    public OneReadAtATime(Function<K, T> read, T nothing, Worker worker, UiExecutor ui, BooleanSupplier alive) {
        this.read = Objects.requireNonNull(read, "read");
        this.nothing = nothing;
        this.worker = Objects.requireNonNull(worker, "worker");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = Objects.requireNonNull(alive, "alive");
    }

    /**
     * The answer showing, which a render reads rather than being handed twice.
     *
     * <p>Cached, and that is load-bearing: this is called from the loop, and answering it by calling
     * {@code read} again would run a worker's question on the thread that paints — the defect this class is
     * about, reintroduced through its own accessor.
     */
    public T showing() {
        return showing == null ? nothing : showingValue;
    }

    /** The key whose answer is showing, or null before the first one lands. */
    public K showingKey() {
        return showing;
    }

    /** Whether a read is in the air, which is what rule 2 turns on. */
    public boolean reading() {
        return reading != null;
    }

    /**
     * Asks for {@code key}, starting a read only if one is needed.
     *
     * <p>Call from the loop. Returns at once; the answer reaches {@code render} later, on the loop, and only
     * if {@code alive} still says so and {@code key} is still what is wanted.
     */
    public void wants(K key, Consumer<T> render) {
        Objects.requireNonNull(render, "render");
        if (!alive.getAsBoolean()) {
            return;
        }
        this.wanted = key;
        if (showing != null && !Objects.equals(wanted, showing)) {
            // Rule 4. `showing != null` is load-bearing and was learned by writing the tests: without it the
            // very first ask renders `nothing` before anything has landed, and four keys arriving during one
            // read render four more. That is the difference between this push API and the pull-based original
            // it came from -- there, clearing the field was invisible until the caller next looked, so the
            // condition could be the bare comparison. Here the clear IS a render, so it has to be a render
            // that somebody would notice: there is something on screen, and it is the wrong thing.
            showing = null;
            showingValue = null;
            render.accept(nothing);
        }
        startIfNeeded(render);
    }

    private void startIfNeeded(Consumer<T> render) {
        if (reading != null || Objects.equals(wanted, showing)) {
            // Rules 1 and 2: a read is already in the air and will come back here when it lands, or what is
            // showing is already what is wanted. A driver repeating a key arrives here and leaves.
            return;
        }
        if (wanted == null) {
            showing = null;
            showingValue = null;
            render.accept(nothing);
            return;
        }
        K mine = wanted;
        this.reading = mine;
        worker.run(() -> {
            T answer;
            try {
                answer = read.apply(mine);
            } catch (RuntimeException readFailed) {
                // The view empties rather than keeping another key's answer under this key's name, which is
                // the lesser of the two wrong screens. A caller that wants to say so logs in `read`.
                answer = nothing;
            }
            T landed = answer;
            ui.async(() -> {
                this.reading = null;
                if (!alive.getAsBoolean()) {
                    return;
                }
                if (Objects.equals(mine, wanted)) {
                    showing = mine;
                    showingValue = landed;
                    render.accept(landed);
                }
                // And whatever arrived while this was in the air, now that nothing is.
                startIfNeeded(render);
            });
        });
    }
}
