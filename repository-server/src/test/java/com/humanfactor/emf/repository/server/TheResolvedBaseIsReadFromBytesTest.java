package com.humanfactor.emf.repository.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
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
 * Phase 6 of ADR 0017: a resolve reads its base state out of the stored bytes instead of materialising it.
 *
 * <p>Every existing resolve test stayed green through this change, which is the point and is also <b>not
 * evidence that anything happened</b> — a seam that is never taken passes those tests too. So this asserts the
 * thing the suite cannot see: the project a resolve hands back is read from bytes, holds nothing until it is
 * asked, and still answers exactly what the eager path answered.
 *
 * <p>The counter-arm is the in-memory provider, which holds decoded versions and has no bytes to be lazy about.
 * It must keep resolving eagerly — the capability is a probe, and a probe that matched everything would be a
 * cast.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TheResolvedBaseIsReadFromBytesTest {

    private static int dbSeq;

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private static DataSource freshDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:lazyresolve" + dbSeq++ + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    /** A project of {@code n} elements, shared into {@code service}, then {@code commits} commits on top. */
    private static VersionId buildHistory(RepositoryService service, String projectId, int n, int commits) {
        InMemoryProject initial = new InMemoryProject();
        for (int i = 0; i < n; i++) {
            ModelElement e = ModelElement.create(id("element-" + i), "Track");
            e.setAttribute("title", "Track " + i + " with a title long enough to be worth storing");
            initial.addElement(e);
        }
        Version root = service.share(projectId, initial,
                new LogMessage("scott", Instant.ofEpochSecond(1), "share"));
        VersionId head = root.id();
        for (int c = 0; c < commits; c++) {
            List<AbstractOperation> ops = new ArrayList<>();
            ops.add(new AttributeOperation(id("element-" + (c % n)), "title", null, "edited in commit " + c));
            LogMessage log = new LogMessage("scott", Instant.ofEpochSecond(2 + c), "edit " + c);
            head = service.commit(projectId, Branch.DEFAULT, new ChangePackage(ops, log), log).id();
        }
        return head;
    }

    @Test
    void a_jdbc_resolve_hands_back_a_project_read_from_the_blob() {
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(freshDatabase());
        VersioningEngine engine = new VersioningEngine(provider, 100);
        VersionId head = buildHistory(new RepositoryService(engine), "p", 40, 3);

        Project resolved = engine.resolve("p", head);
        BlobBackedProject lazy = assertInstanceOf(BlobBackedProject.class, resolved,
                "a resolve over stored bytes should not materialise the snapshot to replay onto it");
        assertEquals(3, lazy.residentElements(),
                "only the elements the three replayed commits touched are resident");
        assertEquals(40, count(resolved), "and the project is all forty elements");
        assertEquals("edited in commit 2", resolved.element(id("element-2")).getAttribute("title"));
        assertEquals("Track 5 with a title long enough to be worth storing",
                resolved.element(id("element-5")).getAttribute("title"));
    }

    @Test
    void the_lazy_resolve_answers_what_the_eager_one_answered() {
        JdbcPersistenceProvider jdbc = new JdbcPersistenceProvider(freshDatabase());
        VersioningEngine overBytes = new VersioningEngine(jdbc, 100);
        VersionId head = buildHistory(new RepositoryService(overBytes), "p", 60, 5);

        VersioningEngine overGraphs = new VersioningEngine(new InMemoryPersistenceProvider(), 100);
        VersionId sameHead = buildHistory(new RepositoryService(overGraphs), "p", 60, 5);

        assertEquals(ProjectDigest.of(overGraphs.resolve("p", sameHead)),
                ProjectDigest.of(overBytes.resolve("p", head)),
                "the same history must resolve to the same state whichever way the base was read");
    }

    @Test
    void the_in_memory_provider_still_resolves_eagerly() {
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), 100);
        VersionId head = buildHistory(new RepositoryService(engine), "p", 10, 2);
        Project resolved = engine.resolve("p", head);
        assertFalse(resolved instanceof BlobBackedProject,
                "there are no stored bytes here; the probe must miss rather than cast");
        assertEquals(10, count(resolved));
    }

    @Test
    void a_resolve_of_the_snapshot_itself_is_lazy_too() {
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(freshDatabase());
        VersioningEngine engine = new VersioningEngine(provider, 100);
        InMemoryProject initial = new InMemoryProject();
        for (int i = 0; i < 20; i++) {
            initial.addElement(ModelElement.create(id("element-" + i), "Track"));
        }
        Version root = new RepositoryService(engine).share("p", initial,
                new LogMessage("scott", Instant.ofEpochSecond(1), "share"));

        Project resolved = engine.resolve("p", root.id());
        BlobBackedProject lazy = assertInstanceOf(BlobBackedProject.class, resolved);
        assertEquals(0, lazy.residentElements(), "nothing was replayed, so nothing is resident");
        assertTrue(resolved.contains(id("element-7")));
        assertEquals(0, lazy.residentElements(), "and asking whether it is there does not make it resident");
    }

    private static int count(Project project) {
        int n = 0;
        for (ModelElementId ignored : project.elementIds()) {
            n++;
        }
        return n;
    }
}
