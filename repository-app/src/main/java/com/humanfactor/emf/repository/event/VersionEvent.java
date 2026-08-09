package com.humanfactor.emf.repository.event;

import com.humanfactor.emf.repository.version.VersionId;

/** A best-effort notification that a project advanced to a new version (spec §14.5). */
public record VersionEvent(String projectId, String branch, VersionId version) {
}
