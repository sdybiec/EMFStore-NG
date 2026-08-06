package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.snapshot.InMemorySnapshotPolicy;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the per-project snapshot interval (design note admin-operator-ui follow-on): the
 * {@link InMemorySnapshotPolicy} override/clear semantics, and — the point — that the {@link VersioningEngine}
 * captures snapshots at the overridden cadence rather than the global default.
 */
class SnapshotPolicyTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");

    @Test
    void inMemoryOverrideAndClear() {
        InMemorySnapshotPolicy policy = new InMemorySnapshotPolicy(5);
        assertEquals(5, policy.intervalFor("p"));
        assertNull(policy.overrideFor("p"));

        policy.setInterval("p", 3);
        assertEquals(3, policy.intervalFor("p"));
        assertEquals(3, policy.overrideFor("p"));
        assertEquals(5, policy.intervalFor("other"), "other projects still use the default");

        policy.clear("p");
        assertEquals(5, policy.intervalFor("p"));
        assertNull(policy.overrideFor("p"));

        assertThrows(IllegalArgumentException.class, () -> policy.setInterval("p", 0));
    }

    @Test
    void theEngineHonorsaPerProjectOverride() {
        InMemorySnapshotPolicy policy = new InMemorySnapshotPolicy(5); // global default 5
        policy.setInterval("hot", 3);                                   // this project snapshots every 3

        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        VersioningEngine engine = new VersioningEngine(store, policy);

        engine.share("hot", bookProject(), log); // v0 (always snapshotted)
        String prev = null;
        for (int i = 1; i <= 9; i++) {
            String title = "t" + i;
            engine.commit("hot", Branch.DEFAULT, retitle(prev, title), log);
            prev = title;
        }

        Map<Integer, Boolean> snapshotBySeq = new TreeMap<>();
        for (Version v : store.versions("hot")) {
            snapshotBySeq.put(v.sequence(), v.hasSnapshot());
        }
        // Override 3 → snapshots at seq 0 (root), 3, 6, 9 — NOT at 5 (which the default would have chosen).
        assertTrue(snapshotBySeq.get(0));
        assertTrue(snapshotBySeq.get(3));
        assertTrue(snapshotBySeq.get(6));
        assertTrue(snapshotBySeq.get(9));
        assertFalse(snapshotBySeq.get(5), "seq 5 must NOT be a snapshot under an interval of 3");
        assertFalse(snapshotBySeq.get(4));
    }

    @Test
    void anUnoverriddenProjectStillUsesTheDefault() {
        InMemorySnapshotPolicy policy = new InMemorySnapshotPolicy(5);
        policy.setInterval("hot", 3);
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        VersioningEngine engine = new VersioningEngine(store, policy);

        engine.share("cool", bookProject(), log);
        String prev = null;
        for (int i = 1; i <= 6; i++) {
            engine.commit("cool", Branch.DEFAULT, retitle(prev, "t" + i), log);
            prev = "t" + i;
        }
        Version atFive = versionAtSeq(store, "cool", 5);
        assertTrue(atFive.hasSnapshot(), "the default of 5 applies to a project with no override");
    }

    private Version versionAtSeq(InMemoryPersistenceProvider store, String project, int seq) {
        for (Version v : store.versions(project)) {
            if (v.sequence() == seq) {
                return v;
            }
        }
        throw new AssertionError("no version at seq " + seq);
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage retitle(String from, String to) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", from, to)), log);
    }
}
