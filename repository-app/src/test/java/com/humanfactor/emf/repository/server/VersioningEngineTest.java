package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersioningEngineTest {

    private static final String P = "proj";
    private final ModelElementId e = ModelElementId.fromString("e");
    private final LogMessage log = new LogMessage("scott", Instant.EPOCH, "msg");

    private VersioningEngine engine;

    @BeforeEach
    void setUp() {
        engine = new VersioningEngine(new InMemoryPersistenceProvider(), 5);
    }

    private InMemoryProject initial() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(e, "Book"));
        return p;
    }

    private ChangePackage setTitle(Object oldValue, Object newValue) {
        return new ChangePackage(List.of(new AttributeOperation(e, "title", oldValue, newValue)), log);
    }

    private Object title(Project project) {
        return project.element(e).getAttribute("title");
    }

    @Test
    void shareCreatesSnapshottedRoot() {
        Version v0 = engine.share(P, initial(), log);
        assertEquals("v0", v0.id().value());
        assertTrue(v0.hasSnapshot());
        assertNull(title(engine.resolve(P, v0.id())));
    }

    @Test
    void commitsAreMaterializable() {
        engine.share(P, initial(), log);
        Version v1 = engine.commit(P, setTitle(null, "A"), log);
        Version v2 = engine.commit(P, setTitle("A", "B"), log);

        assertNull(title(engine.resolve(P, engine.history(P, Branch.DEFAULT).get(0).id())));
        assertEquals("A", title(engine.resolve(P, v1.id())));
        assertEquals("B", title(engine.resolve(P, v2.id())));
    }

    @Test
    void getChangesReturnsDiffBetweenVersions() {
        Version v0 = engine.share(P, initial(), log);
        engine.commit(P, setTitle(null, "A"), log);
        Version v2 = engine.commit(P, setTitle("A", "B"), log);

        List<AbstractOperation> diff = engine.getChanges(P, v0.id(), v2.id());
        assertEquals(2, diff.size());
    }

    @Test
    void snapshotsAreSpacedAndRootAlwaysSnapshots() {
        engine.share(P, initial(), log); // v0, snapshot
        Object prev = null;
        Version last = null;
        for (int i = 1; i <= 6; i++) {
            String v = "t" + i;
            last = engine.commit(P, setTitle(prev, v), log);
            prev = v;
        }
        // interval 5 → snapshots at v0 and v5 only
        assertTrue(engine.history(P, Branch.DEFAULT).get(0).hasSnapshot());   // v0
        assertTrue(engine.history(P, Branch.DEFAULT).stream()
                .anyMatch(x -> x.id().value().equals("v5") && x.hasSnapshot()));
        assertFalse(engine.history(P, Branch.DEFAULT).stream()
                .anyMatch(x -> x.id().value().equals("v6") && x.hasSnapshot()));
        // resolving a post-snapshot version replays from the nearest snapshot correctly
        assertEquals("t6", title(engine.resolve(P, last.id())));
    }

    @Test
    void branchingForksHistoryAndSnapshotsTheBranchPoint() {
        engine.share(P, initial(), log);
        Version v1 = engine.commit(P, setTitle(null, "A"), log);

        engine.createBranch(P, v1.id(), "feature");
        Version ff = engine.commit(P, "feature", setTitle("A", "F"), log);

        assertEquals("feature", ff.branch());
        assertEquals(v1.id(), ff.previous());
        assertTrue(ff.hasSnapshot(), "branch point should be snapshotted");
        assertEquals("F", title(engine.resolve(P, ff.id())));
        // trunk head is unaffected by the branch commit
        assertEquals("A", title(engine.resolve(P, engine.requireBranch(P, Branch.DEFAULT).head())));
        // branch history includes inherited trunk ancestry
        assertEquals(List.of("v0", "v1", "v2"),
                engine.history(P, "feature").stream().map(x -> x.id().value()).toList());
    }
}
