package com.humanfactor.emf.repository.history;

import com.humanfactor.emf.repository.version.VersionId;

import java.time.Instant;

/**
 * View-model row for the history browser (spec §6.3): a version's identity, branch, and
 * accounting information (author, time, message) plus a summary of its changes.
 */
public record VersionInfo(VersionId id, String branch, int sequence,
                          String author, Instant timestamp, String message,
                          boolean hasSnapshot, ChangeSummary changes) {
}
