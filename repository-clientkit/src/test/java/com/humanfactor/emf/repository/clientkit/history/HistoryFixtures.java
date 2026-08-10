package com.humanfactor.emf.repository.clientkit.history;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;

/** Fixtures for the History Browser tests: history entries and operation trees. */
final class HistoryFixtures {

    private HistoryFixtures() {
    }

    static VersionId v(String id) {
        return VersionId.of(id);
    }

    static HistoryEntry entry(String id, String branch, String previous) {
        return new HistoryEntry(v(id), branch, "alice", "msg " + id, 1, false,
                previous == null ? null : v(previous), null, List.of());
    }

    static HistoryEntry merge(String id, String branch, String previous, String mergedFrom, String... tags) {
        return new HistoryEntry(v(id), branch, "alice", "merge " + id, 2, true,
                v(previous), v(mergedFrom), List.of(tags));
    }

    static AbstractOperation leaf(String id) {
        return new Leaf(ModelElementId.fromString(id));
    }

    static AbstractOperation composite(AbstractOperation... children) {
        return new CompositeOperation(List.of(children));
    }

    private static final class Leaf extends AbstractOperation {
        private final ModelElementId id;

        Leaf(ModelElementId id) {
            this.id = id;
        }

        @Override public void apply(Project project) { /* no-op fixture */ }
        @Override public AbstractOperation reverse() { return this; }
        @Override public ModelElementId modelElementId() { return id; }
    }
}
