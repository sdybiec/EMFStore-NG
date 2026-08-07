package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.merge.Decision;
import java.util.List;

/**
 * The unified per-sync conflict inbox surfaced by {@code conflicts()} (spec §8.2):
 * blocking hard {@link Decision}s plus non-blocking soft warnings.
 */
public record ConflictInbox(List<Decision> decisions, List<String> softWarnings) {}
