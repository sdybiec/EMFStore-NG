package com.humanfactor.emf.emfstore.event;

import com.humanfactor.emf.emfstore.version.VersionId;

/** A best-effort notification that a project advanced to a new version (spec §14.5). */
public record VersionEvent(String projectId, String branch, VersionId version) {
}
