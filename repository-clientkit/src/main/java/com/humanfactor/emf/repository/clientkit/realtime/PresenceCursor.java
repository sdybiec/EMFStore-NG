package com.humanfactor.emf.repository.clientkit.realtime;

/**
 * A peer's caret within a structure element (design note {@code presence-websocket-channel.md}, character-level
 * cursors): the {@code username} and their parsed {@link PresenceLocation}. Produced by
 * {@link PresenceRegistry#cursorsAt} for an editor that paints remote carets, so it always carries a caret
 * ({@code location.hasCaret()} is true).
 */
public record PresenceCursor(String username, PresenceLocation location) {
}
