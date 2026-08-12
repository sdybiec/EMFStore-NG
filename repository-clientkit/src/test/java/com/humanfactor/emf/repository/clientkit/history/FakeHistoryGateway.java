package com.humanfactor.emf.repository.clientkit.history;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** An in-memory {@link HistoryGateway} for the History Browser tests. */
final class FakeHistoryGateway implements HistoryGateway {

    List<HistoryEntry> entries = List.of();
    List<String> branches = List.of();
    VersionId head;
    List<AbstractOperation> changes = List.of();
    Map<VersionId, List<AbstractOperation>> changesByTo = Map.of(); // per-version own change set (keyed by `to`)
    VersionId lastFrom; // captures the last changesBetween(from, …) so ordering can be asserted
    VersionId lastTo;

    @Override
    public List<HistoryEntry> history(String projectId, String branch) {
        return entries;
    }

    @Override
    public List<String> branches(String projectId) {
        return branches;
    }

    @Override
    public VersionId headOf(String projectId, String branch) {
        return head;
    }

    @Override
    public List<AbstractOperation> changesBetween(String projectId, VersionId from, VersionId to) {
        lastFrom = from;
        lastTo = to;
        return changesByTo.getOrDefault(to, changes);
    }

    final Map<String, VersionId> tagStore = new LinkedHashMap<>(); // name → version, records tag/removeTag calls

    @Override
    public void tag(String projectId, VersionId version, String name) {
        tagStore.put(name, version);
    }

    @Override
    public boolean removeTag(String projectId, String name) {
        return tagStore.remove(name) != null;
    }

    @Override
    public Map<String, VersionId> tags(String projectId) {
        return tagStore;
    }
}
