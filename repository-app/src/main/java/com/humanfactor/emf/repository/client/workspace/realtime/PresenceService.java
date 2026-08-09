package com.humanfactor.emf.repository.client.workspace.realtime;

import java.util.List;

/** SPI — ephemeral, READ-scoped presence over the push channel (spec §10.5). Advisory only. */
public interface PresenceService {
    void announce(Presence presence);
    List<Presence> presentIn(String projectId);
}
