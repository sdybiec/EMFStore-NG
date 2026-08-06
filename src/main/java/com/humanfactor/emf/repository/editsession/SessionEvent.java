package com.humanfactor.emf.repository.editsession;

import com.humanfactor.emf.repository.version.VersionId;

/**
 * A push hint from an {@link EditSession} to its view (spec §3.2, Tier B). Best-effort and at-most-once, like
 * the underlying {@code event/VersionEvent} — the view re-renders authoritative state from the session on each
 * hint rather than trusting the event's payload (the hint-then-pull shape). The {@code head} is the relevant
 * version for the kind: the session's base after a {@link Kind#COMMITTED}/{@link Kind#UPDATED}, the peer's new
 * branch head for a {@link Kind#REMOTE_ADVANCED}, and the (unchanged) base for a local {@link Kind#EDITED}.
 */
public record SessionEvent(String sessionKey, Kind kind, VersionId head) {

    public enum Kind {
        /** A local edit was recorded — the session's model changed; re-render. */
        EDITED,
        /** The session committed; its base advanced to {@code head}. */
        COMMITTED,
        /** The session pulled remote changes; its model and base advanced to {@code head}. */
        UPDATED,
        /** A peer moved the branch head past this session's base ({@code head}) — a hint to {@code update()}. */
        REMOTE_ADVANCED,
        /** This node is draining — the view should reconnect to another node and replay its uncommitted edits. */
        RELOCATING
    }
}
