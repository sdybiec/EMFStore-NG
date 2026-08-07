package com.humanfactor.emf.repository.client.workspace;

/** Lightweight immutable handle to a registered {@link ServerInfo} (spec §4). */
public record ServerRef(String serverId) {}
