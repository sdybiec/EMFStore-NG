package com.humanfactor.emf.repository.it.protocol;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Characterizes the <b>per-project commit-serialization ceiling</b> (production-readiness PROD-14). Commits to
 * one project are serialized by the commit coordinator (single-writer per project — {@code LocalCommitCoordinator}
 * in one JVM, {@code JdbcCommitCoordinator} fleet-wide), so concurrent writers to the same project cannot
 * exceed the throughput of a sequential stream. This measures that best-case sequential rate — the ceiling a
 * hot project runs into — and asserts it is comfortably high, documenting the number for capacity planning.
 */
class CommitCeilingBenchmarkTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");

    @Test
    void measuresSequentialCommitThroughputForOneProject() {
        RepositoryService svc = new RepositoryService(new InMemoryPersistenceProvider());
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        VersionId base = svc.share("hot", p, log).id();

        int commits = 300;
        // Warm up the JIT a little so the measured rate is representative.
        for (int i = 0; i < 50; i++) {
            base = svc.commit("hot", Branch.DEFAULT, base,
                    new ChangePackage(List.of(new AttributeOperation(book, "n", null, "w" + i)), log), log).id();
        }

        long startNanos = System.nanoTime();
        String prev = null;
        for (int i = 0; i < commits; i++) {
            String v = "v" + i;
            base = svc.commit("hot", Branch.DEFAULT, base,
                    new ChangePackage(List.of(new AttributeOperation(book, "title", prev, v)), log), log).id();
            prev = v;
        }
        long elapsedNanos = System.nanoTime() - startNanos;
        double commitsPerSecond = commits / (elapsedNanos / 1_000_000_000.0);

        // The head reflects the last commit — every commit landed, serialized, on one project.
        assertEquals(v(commits - 1), svc.checkout("hot", Branch.DEFAULT).project().element(book).getAttribute("title"));
        // A sanity floor, not a tight SLA — the point is to record the ceiling, printed below.
        assertTrue(commitsPerSecond > 100, "per-project commit ceiling unexpectedly low: " + commitsPerSecond + "/s");
        System.out.printf("per-project commit ceiling: %.0f commits/s (%d commits in %.1f ms)%n",
                commitsPerSecond, commits, elapsedNanos / 1_000_000.0);
    }

    private static String v(int i) {
        return "v" + i;
    }
}
