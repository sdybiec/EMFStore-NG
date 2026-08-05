package com.humanfactor.emf.repository.history;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.Canonization;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;

/**
 * Headless view-model for the history browser (spec §6.3): the version tree, branches,
 * change logs, and diffs. The RCP history-browser UI renders this model.
 */
public final class HistoryBrowser {

    private final VersioningEngine engine;

    public HistoryBrowser(VersioningEngine engine) {
        this.engine = engine;
    }

    /** The change log of a branch (oldest first), each row with its change summary. */
    public List<VersionInfo> log(String projectId, String branch) {
        return engine.history(projectId, branch).stream().map(this::toInfo).toList();
    }

    /**
     * The operation-level diff between two versions. Per spec §6 the diff is the <b>concatenation and
     * canonization</b> of the change packages on the path, so redundancy that spans commit boundaries — a
     * value set in one version and re-set in the next, an element created then later deleted — collapses here.
     * The raw {@link VersioningEngine#getChanges} primitive stays faithful (it returns each version's stored
     * package verbatim, as sync and transport require); canonization is applied at this diff view.
     */
    public Diff diff(String projectId, VersionId from, VersionId to) {
        List<AbstractOperation> ops = Canonization.canonize(engine.getChanges(projectId, from, to));
        return new Diff(from, to, ops, OperationStats.summarize(ops));
    }

    public List<Branch> branches(String projectId) {
        return engine.branches(projectId);
    }

    private VersionInfo toInfo(Version v) {
        LogMessage log = v.changePackage().logMessage();
        return new VersionInfo(v.id(), v.branch(), v.sequence(),
                log.author(), log.timestamp(), log.message(), v.hasSnapshot(),
                OperationStats.summarize(v.changePackage().operations()));
    }
}
