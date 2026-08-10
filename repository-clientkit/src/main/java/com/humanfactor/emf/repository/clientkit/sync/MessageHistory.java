package com.humanfactor.emf.repository.clientkit.sync;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * The "Previous messages" combo backing (drill-down {@code vellum-rcp-commit-update-dialogs.md} §6): a bounded,
 * most-recent-first list of commit log messages typed in this workspace, de-duplicated. Server-side recent
 * messages (from history, M7) are merged in by the UI on top of this local MRU.
 */
public final class MessageHistory {

    private static final int DEFAULT_MAX = 10;

    private final int max;
    private final Deque<String> mru = new ArrayDeque<>();

    public MessageHistory() {
        this(DEFAULT_MAX);
    }

    public MessageHistory(int max) {
        if (max < 1) {
            throw new IllegalArgumentException("max must be >= 1: " + max);
        }
        this.max = max;
    }

    /** Record a used message at the front; blank is ignored, a repeat moves to front, and the tail is trimmed. */
    public void record(String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        mru.remove(message);
        mru.addFirst(message);
        while (mru.size() > max) {
            mru.removeLast();
        }
    }

    /** The messages, most-recent first (immutable). */
    public List<String> recent() {
        return List.copyOf(mru);
    }
}
