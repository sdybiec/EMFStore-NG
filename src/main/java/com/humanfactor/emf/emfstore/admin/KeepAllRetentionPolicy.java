package com.humanfactor.emf.emfstore.admin;

import com.humanfactor.emf.emfstore.version.Version;
import com.humanfactor.emf.emfstore.version.VersionId;

import java.util.List;

/** Default retention policy (spec §13.2, §16): never prune. */
public final class KeepAllRetentionPolicy implements RetentionPolicy {

    @Override
    public List<VersionId> selectForPruning(List<Version> history) {
        return List.of();
    }
}
