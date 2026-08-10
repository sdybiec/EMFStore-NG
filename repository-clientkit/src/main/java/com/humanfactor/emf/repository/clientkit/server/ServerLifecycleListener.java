package com.humanfactor.emf.repository.clientkit.server;

/**
 * Notified on every {@link LocalServerController} state transition (drill-down
 * {@code vellum-rcp-local-server-and-acl.md}, Part A) so the Repositories view can reflect the server's status
 * without polling.
 *
 * @param from the previous state
 * @param to   the new state
 */
@FunctionalInterface
public interface ServerLifecycleListener {

    void serverStateChanged(ServerState from, ServerState to);
}
