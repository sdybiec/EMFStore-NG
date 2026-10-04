package com.humanfactor.emf.repository.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.codec.BlobBackedProject;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.snapshot.SnapshotPolicy;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * The two ways to read a base state, run side by side — which is why {@code withEagerSnapshotReads()} exists.
 *
 * <p>ADR 0017 phase 6 changed what {@code resolve} hands back to every caller in the server. {@code
 * ProjectContract} is what says they cannot tell; this is what says the change did something, and <b>a claim that
 * broad deserves a comparison rather than only an assertion</b>. "The lazy arm holds the overlay and the eager arm
 * holds the project" cannot be stated by running one of them.
 *
 * <p>It is also the thing that stops the switch rotting. Two live paths through a storage layer is two things to
 * keep right, and the one nobody selects is the one that quietly stops working; both arms run here on every build,
 * over the same history, and are required to agree on the model and to disagree on the residency.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TheLazyAndEagerArmsAreComparedTest {

    private static final LogMessage LOG = new LogMessage("scott", Instant.ofEpochSecond(1), "a commit");

    private static int dbSeq;

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private static DataSource freshDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:arms" + dbSeq++ + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    /** 200 elements, then 5 commits each editing one of them. Identical on both arms. */
    private static VersionId buildHistory(RepositoryService service) {
        InMemoryProject initial = new InMemoryProject();
        for (int i = 0; i < 200; i++) {
            ModelElement e = ModelElement.create(id("element-" + i), "Track");
            e.setAttribute("title", "Track " + i + " with a title long enough to be worth storing");
            initial.addElement(e);
        }
        VersionId head = service.share("p", initial, LOG).id();
        for (int c = 0; c < 5; c++) {
            List<AbstractOperation> ops = new ArrayList<>();
            ops.add(new AttributeOperation(id("element-" + c), "title", null, "edited in " + c));
            head = service.commit("p", Branch.DEFAULT, new ChangePackage(ops, LOG), LOG).id();
        }
        return head;
    }

    private static int count(Project project) {
        int n = 0;
        for (ModelElementId ignored : project.elementIds()) {
            n++;
        }
        return n;
    }

    @Test
    void the_two_arms_resolve_to_the_same_model_and_hold_different_amounts_of_it() {
        JdbcPersistenceProvider lazyProvider = new JdbcPersistenceProvider(freshDatabase());
        VersioningEngine lazyEngine = new VersioningEngine(lazyProvider, SnapshotPolicy.bounded(100, 500));
        VersionId lazyHead = buildHistory(new RepositoryService(lazyEngine));

        JdbcPersistenceProvider eagerProvider =
                new JdbcPersistenceProvider(freshDatabase()).withEagerSnapshotReads();
        VersioningEngine eagerEngine = new VersioningEngine(eagerProvider, SnapshotPolicy.bounded(100, 500));
        VersionId eagerHead = buildHistory(new RepositoryService(eagerEngine));

        assertTrue(lazyProvider.readsSnapshotsLazily());
        assertFalse(eagerProvider.readsSnapshotsLazily());

        Project lazy = lazyEngine.resolve("p", lazyHead);
        Project eager = eagerEngine.resolve("p", eagerHead);

        // They agree about the model, by the one definition the product uses for that question.
        assertEquals(ProjectDigest.of(eager), ProjectDigest.of(lazy),
                "the same history must resolve to the same state whichever way the base was read");
        assertEquals(count(eager), count(lazy));
        assertEquals(200, count(lazy));

        // And they disagree about what they hold, which is the whole change.
        BlobBackedProject fromBytes = assertInstanceOf(BlobBackedProject.class, lazy,
                "the lazy arm reads its base out of the blob");
        assertFalse(eager instanceof BlobBackedProject, "the eager arm materialises it, as every build used to");
        assertEquals(5, fromBytes.residentElements(),
                "the five elements the five replayed commits touched, out of two hundred");
    }

    @Test
    void the_eager_arm_is_the_way_back_and_is_exercised_rather_than_merely_offered() {
        // A switch nothing selects is a switch nobody finds out is broken. This is the selection.
        JdbcPersistenceProvider eagerProvider =
                new JdbcPersistenceProvider(freshDatabase()).withEagerSnapshotReads();
        VersioningEngine engine = new VersioningEngine(eagerProvider, SnapshotPolicy.fixed(100));
        RepositoryService service = new RepositoryService(engine);
        VersionId head = buildHistory(service);

        Project resolved = engine.resolve("p", head);
        assertFalse(resolved instanceof BlobBackedProject);
        assertEquals("edited in 3", resolved.element(id("element-3")).getAttribute("title"));
        assertEquals("Track 50 with a title long enough to be worth storing",
                resolved.element(id("element-50")).getAttribute("title"));
    }
}
