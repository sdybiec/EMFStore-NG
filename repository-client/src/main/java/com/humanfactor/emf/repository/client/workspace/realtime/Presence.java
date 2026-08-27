package com.humanfactor.emf.repository.client.workspace.realtime;

import com.humanfactor.emf.repository.model.ModelElementId;
import java.time.Instant;

/** Ephemeral awareness: who is editing which structure node (offline-client spec §10.5). Never persisted. */
public record Presence(String username, ModelElementId structureNode, Instant since) {}
