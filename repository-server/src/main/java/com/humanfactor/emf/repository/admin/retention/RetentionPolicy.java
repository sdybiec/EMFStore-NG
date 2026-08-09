package com.humanfactor.emf.repository.admin.retention;

import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;

/**
 * History retention policy (spec §13.2). Given a branch's history (oldest first),
 * returns the versions eligible for pruning. Pruning never selects the root or the
 * branch head — a safe re-baseline truncates only interior/old history.
 */
public interface RetentionPolicy {

    List<VersionId> selectForPruning(List<Version> history);
}
