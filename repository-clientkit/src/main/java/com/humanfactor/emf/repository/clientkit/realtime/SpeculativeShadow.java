package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A discardable preview overlay of another client's <em>uncommitted</em> incoming operations — the L3 editing
 * frontier (offline-client spec §10.6). While a peer types, their not-yet-committed operations can be streamed in and
 * {@linkplain #apply speculatively applied} to a throwaway overlay so the local user sees the change forming live.
 * The speculation is never authoritative: on the peer's commit it is {@linkplain #reconcileOnCommit reconciled} to
 * the authoritative committed change (whatever the server actually recorded, which may differ from the preview), and
 * if the peer abandons the edit it is {@linkplain #drop dropped} with no trace.
 *
 * <p>This is the overlay's lifecycle model — the state machine and the ops it holds — kept pure and headless-testable.
 * It has no live source yet: streaming uncommitted ops needs a bidirectional channel the commit-only version-event SSE
 * deliberately does not provide (per the realtime design note), so this binds to a future WebSocket frontier. A shadow
 * belongs to one editor and is touched only on that editor's thread; it carries no synchronization of its own.
 */
public final class SpeculativeShadow {

    /** Where a shadow is in its lifecycle. */
    public enum State {
        /** No speculative ops yet. */
        EMPTY,
        /** Holding speculative, uncommitted preview ops. */
        SPECULATING,
        /** The peer committed; the overlay now holds the authoritative committed ops. */
        RECONCILED,
        /** The peer abandoned the edit; the overlay was discarded. */
        DROPPED
    }

    private final List<AbstractOperation> overlay = new ArrayList<>();
    private State state = State.EMPTY;

    /** Speculatively apply one uncommitted incoming op to the preview overlay. */
    public void apply(AbstractOperation op) {
        overlay.add(Objects.requireNonNull(op, "op"));
        state = State.SPECULATING;
    }

    /**
     * The peer committed: replace the speculation with the authoritative committed operations (offline-client spec §10.6). The
     * preview is <em>replaced</em>, not appended to — the committed change is the source of truth and may differ from
     * what was speculatively shown.
     */
    public void reconcileOnCommit(List<AbstractOperation> authoritative) {
        Objects.requireNonNull(authoritative, "authoritative");
        overlay.clear();
        overlay.addAll(authoritative);
        state = State.RECONCILED;
    }

    /** The peer abandoned the edit: discard the speculative overlay entirely, leaving no trace. */
    public void drop() {
        overlay.clear();
        state = State.DROPPED;
    }

    /** The current overlay operations (the speculative preview, or the authoritative ops after reconcile). */
    public List<AbstractOperation> preview() {
        return List.copyOf(overlay);
    }

    public State state() {
        return state;
    }

    public boolean isEmpty() {
        return overlay.isEmpty();
    }

    public int size() {
        return overlay.size();
    }
}
