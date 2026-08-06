package com.humanfactor.emf.repository.admin.retention;

import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;

/** Default retention policy (spec §13.2, §16): never prune. */
public final class KeepAllRetentionPolicy implements RetentionPolicy {

    @Override
    public List<VersionId> selectForPruning(List<Version> history) {
        return List.of();
    }
}
