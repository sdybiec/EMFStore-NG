package com.humanfactor.emf.repository.it.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

/**
 * A branch is created at an existing version, and whether it exists is asked of the version's header, not of the
 * whole version (Sonoteca D-1028).
 *
 * <p>{@code createBranch} decoded the branch point to see that it was there. A branch point is often the root,
 * which always carries a snapshot, so the check decoded the whole project and threw it away. {@code headerOf}
 * refuses an absent version with the same exception, which is the only thing the check was for.
 */
class ABranchPointIsCheckedWithoutItsSnapshotTest {

    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "test");
    private static int dbSeq;

    @Test
    void a_branch_is_created_at_a_version_whose_blob_cannot_be_read() throws SQLException {
        DataSource ds = freshDatabase();
        VersioningEngine engine = new VersioningEngine(new JdbcPersistenceProvider(ds));
        VersionId root = engine.share("branched", aProject(), LOG).id();
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate("UPDATE versions SET data = X'00'");
        }

        Branch created = engine.createBranch("branched", root, "side");

        assertEquals(root, created.head(), "created at the root, whose blob nothing read");
    }

    @Test
    void and_a_version_that_is_not_there_is_still_refused() {
        VersioningEngine engine = new VersioningEngine(new JdbcPersistenceProvider(freshDatabase()));
        engine.share("absent", aProject(), LOG);

        assertThrows(IllegalArgumentException.class,
                () -> engine.createBranch("absent", VersionId.of("v99"), "side"));
    }

    private static InMemoryProject aProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(ModelElementId.fromString("book"), "Book"));
        return p;
    }

    private static DataSource freshDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:branch-point-" + (++dbSeq) + ";DB_CLOSE_DELAY=-1");
        return ds;
    }
}
