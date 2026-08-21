package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceRegistry;
import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A {@link VellumPresence} for one client over a shared {@link InMemoryPresenceHub}. Several of these — each with its own
 * username, over the <em>same</em> hub — model several collaborators, which is what the "also here" decoration needs:
 * client A selects an element and {@link #here announces} it; client B's {@link #peersAt} then reports A on that element,
 * and B's editor decorates it.
 *
 * <p>It reuses the real client-side {@link PresenceRegistry} exactly as the kit's
 * {@link com.humanfactor.emf.repository.clientkit.realtime.PresenceManager} does: hub snapshots are fed to
 * {@link PresenceRegistry#replace}, and {@link #peersAt}/{@link #peersIn} read back the registry's element-matched,
 * self-excluded view (a caret-level peer still matches its element, per the registry's contract). Only the transport is
 * swapped out — the presence model is the production one.
 */
public final class InMemoryVellumPresence implements VellumPresence {

    /** The project-root marker: present in a project, but not on any particular element. */
    private static final ModelElementId ROOT = ModelElementId.fromString("vellum:presence-root");

    private final InMemoryPresenceHub hub;
    private final String username;
    private final PresenceRegistry registry = new PresenceRegistry();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    @SuppressWarnings("unused") // held so the hub keeps notifying us for this presence's lifetime
    private final AutoCloseable hubRegistration;

    public InMemoryVellumPresence(InMemoryPresenceHub hub, String username) {
        this.hub = hub;
        this.username = username;
        this.hubRegistration = hub.register((projectId, peers) -> {
            registry.replace(projectId, peers); // authoritative snapshot, exactly like a server 'present' frame
            fire();
        });
    }

    public String username() {
        return username;
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public void enter(String projectId) {
        hub.announce(projectId, username, ROOT);
    }

    @Override
    public void here(String projectId, ModelElementId element) {
        hub.announce(projectId, username, element == null ? ROOT : element);
    }

    @Override
    public List<String> peersAt(String projectId, ModelElementId element) {
        if (element == null) {
            return List.of();
        }
        return others(registry.peersAt(projectId, element));
    }

    @Override
    public List<String> peersIn(String projectId) {
        return others(registry.presentIn(projectId));
    }

    @Override
    public AutoCloseable onChange(Runnable listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    @Override
    public void leave(String projectId) {
        hub.withdraw(projectId, username);
    }

    /** Usernames from a peer list, minus the local user, distinct and in the registry's (username) order. */
    private List<String> others(List<Presence> peers) {
        return peers.stream()
                .map(Presence::username)
                .filter(user -> !user.equals(username))
                .distinct()
                .toList();
    }

    private void fire() {
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
                // advisory — a listener must never break presence delivery
            }
        }
    }
}
