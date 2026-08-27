package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.List;

/**
 * The <em>presence</em> seam behind the sample shell's "also here" decoration (offline-client spec §10.5, feature 3) — the ephemeral,
 * advisory awareness of <em>who else</em> is editing a shared project and <em>which element</em> they are on. It is the
 * presence counterpart of {@link VellumConnection}: SWT-free, {@link #NONE off by default}, and swappable for a real
 * transport-backed implementation in a deployment.
 *
 * <p>A host {@linkplain #enter enters} presence for a checked-out project, {@linkplain #here announces} where the local
 * user is as the selection moves, and asks {@link #peersAt}/{@link #peersIn} who else is present — repainting when the
 * {@linkplain #onChange change listener} fires. In production this rides the kit's
 * {@link com.humanfactor.emf.repository.clientkit.realtime.PresenceManager presence WebSocket}; the shell instead wires
 * an {@link InMemoryVellumPresence} over an {@link InMemoryPresenceHub}, so two in-process clients can see each other
 * with no network — exactly as {@link InMemoryVellumConnection} stands in for the sync transport.
 */
public interface VellumPresence {

    /** Whether presence is live (a real or in-memory source is attached); {@link #NONE} reports {@code false}. */
    boolean isEnabled();

    /** Begin presence in a checked-out project: announce the local user as "here" at the project root. */
    void enter(String projectId);

    /** Announce where the local user now is — a structure {@code element}, or {@code null} for the project root. */
    void here(String projectId, ModelElementId element);

    /** The other users (never the local user) present at a specific structure element — the "also here" list. */
    List<String> peersAt(String projectId, ModelElementId element);

    /** The other users present anywhere in a project — used to badge the project in the workspace navigator. */
    List<String> peersIn(String projectId);

    /** Subscribe to presence changes (a repaint callback); the handle unsubscribes on close. */
    AutoCloseable onChange(Runnable listener);

    /** Stop announcing the local user in a project (a clean "left", e.g. when its editor tab closes). */
    void leave(String projectId);

    /** The disconnected default: presence off, no peers, nothing to announce. */
    VellumPresence NONE = new VellumPresence() {
        @Override
        public boolean isEnabled() {
            return false;
        }

        @Override
        public void enter(String projectId) {
            // no presence source
        }

        @Override
        public void here(String projectId, ModelElementId element) {
            // no presence source
        }

        @Override
        public List<String> peersAt(String projectId, ModelElementId element) {
            return List.of();
        }

        @Override
        public List<String> peersIn(String projectId) {
            return List.of();
        }

        @Override
        public AutoCloseable onChange(Runnable listener) {
            return () -> { };
        }

        @Override
        public void leave(String projectId) {
            // no presence source
        }
    };
}
