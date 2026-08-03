package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Validates the §12 persistence extension point: the engine runs unchanged over JDBC. */
class JdbcPersistenceProviderTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private static final String P = "proj";
    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("scott", Instant.EPOCH, "m");

    private VersioningEngine engine;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:repository-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        engine = new VersioningEngine(new JdbcPersistenceProvider(ds), 5);
    }

    private InMemoryProject initial() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage setTitle(Object oldV, Object newV) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", oldV, newV)), log);
    }

    private Object title(Project p) {
        return p.element(book).getAttribute("title");
    }

    @Test
    void shareCommitResolveOverJdbc() {
        engine.share(P, initial(), log);
        Version v1 = engine.commit(P, setTitle(null, "A"), log);
        Version v2 = engine.commit(P, setTitle("A", "B"), log);

        assertEquals("A", title(engine.resolve(P, v1.id())));
        assertEquals("B", title(engine.resolve(P, v2.id())));
        assertEquals(List.of("v0", "v1", "v2"),
                engine.history(P, Branch.DEFAULT).stream().map(v -> v.id().value()).toList());
    }

    @Test
    void snapshotSpacingAndBranchingOverJdbc() {
        engine.share(P, initial(), log);
        Object prev = null;
        Version last = null;
        for (int i = 1; i <= 6; i++) {
            String v = "t" + i;
            last = engine.commit(P, setTitle(prev, v), log);
            prev = v;
        }
        assertEquals("t6", title(engine.resolve(P, last.id()))); // replays from the v5 snapshot

        Version v1 = engine.history(P, Branch.DEFAULT).get(1);
        engine.createBranch(P, v1.id(), "feature");
        Version ff = engine.commit(P, "feature", setTitle("t1", "F"), log);
        assertEquals("F", title(engine.resolve(P, ff.id())));
        assertTrue(ff.hasSnapshot()); // branch point snapshotted, persisted and reloaded
    }
}
