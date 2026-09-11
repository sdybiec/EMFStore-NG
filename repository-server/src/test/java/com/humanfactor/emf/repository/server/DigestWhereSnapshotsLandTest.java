package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.VersionSummaries;
import com.humanfactor.emf.repository.transport.VersionSummary;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Option B</b> of {@code docs/design/detecting-model-drift.md}: the state digest lands exactly where a
 * snapshot does, and travels in the version summary.
 *
 * <p>The claim being tested is a placement claim, not a hashing one. Digesting at the snapshot is what makes the
 * feature free on the common path — the snapshot policy has already decided the state is materialised there — and
 * it is also what makes detection sparse, so this asserts <em>both</em> halves: a digest where a snapshot is, and
 * no digest where one is not. A version of this feature that quietly digested every commit would pass the first
 * assertion and be a different feature with a different cost, landing on the per-project row every node
 * serialises on.
 */
class DigestWhereSnapshotsLandTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private static Project library(String title) {
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(ModelElementId.fromString("b1"), "Book");
        book.setAttribute("title", title);
        p.addElement(book);
        return p;
    }

    private static ChangePackage retitle(String from, String to) {
        List<AbstractOperation> ops = List.of(
                new AttributeOperation(ModelElementId.fromString("b1"), "title", from, to));
        return new ChangePackage(ops, LOG);
    }

    /**
     * With an interval of 3, versions 0 and 3 are snapshotted and carry a digest; 1 and 2 do not.
     *
     * <p>The absent rows are the point. Sparseness is the trade option B makes, and it is only a coherent trade if
     * "no digest here" is a first-class answer rather than an empty string nobody notices.
     */
    @Test
    void aDigestLandsAtEverySnapshotAndNowhereElse() {
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), 3);
        engine.share("P", library("Dune"), LOG);
        engine.commit("P", retitle("Dune", "Dune Messiah"), LOG);
        engine.commit("P", retitle("Dune Messiah", "Children of Dune"), LOG);
        engine.commit("P", retitle("Children of Dune", "God Emperor"), LOG);

        List<Version> history = engine.history("P", Branch.DEFAULT);
        assertEquals(4, history.size(), "expected v0..v3");

        for (Version v : history) {
            if (v.hasSnapshot()) {
                assertNotNull(v.stateDigest(), "a snapshotted version must carry a digest: " + v.id());
                assertTrue(v.stateDigest().startsWith(ProjectDigest.PREFIX), v.stateDigest());
            } else {
                assertNull(v.stateDigest(),
                        "a version with no snapshot must report no digest rather than a stale or invented one: "
                                + v.id());
            }
        }
        assertTrue(history.get(0).hasSnapshot(), "v0 is always snapshotted");
        assertTrue(history.get(3).hasSnapshot(), "the interval of 3 should snapshot v3");
        assertFalse(history.get(1).hasSnapshot(), "v1 is inside the interval; if it is snapshotted this test is "
                + "no longer exercising the sparse half of option B");
    }

    /** The digest a snapshot carries is the digest of the state that snapshot holds. */
    @Test
    void theStoredDigestIsTheDigestOfTheStateItWasTakenFrom() {
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), 1);
        engine.share("P", library("Dune"), LOG);
        engine.commit("P", retitle("Dune", "Dune Messiah"), LOG);

        Version head = engine.history("P", Branch.DEFAULT).get(1);
        assertTrue(head.hasSnapshot(), "an interval of 1 snapshots every version");
        assertEquals(ProjectDigest.of(head.snapshot().state()), head.stateDigest(),
                "the stored digest does not describe the state stored beside it");
        assertEquals(ProjectDigest.of(engine.resolve("P", head.id())), head.stateDigest(),
                "the stored digest does not match the state a client resolving this version would receive — "
                        + "which is the comparison the whole feature exists to make");
    }

    /** The summary a history listing returns carries it, which is how a client ever sees one. */
    @Test
    void theVersionSummaryCarriesTheDigest() {
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), 2);
        engine.share("P", library("Dune"), LOG);
        engine.commit("P", retitle("Dune", "Dune Messiah"), LOG);

        List<VersionSummary> rows = VersionSummaries.from(engine.history("P", Branch.DEFAULT), Map.of());

        assertEquals(2, rows.size());
        for (VersionSummary row : rows) {
            assertEquals(row.hasSnapshot(), row.hasStateDigest(),
                    "a row's digest must be present exactly when its snapshot is: " + row.id());
        }
        assertEquals(engine.history("P", Branch.DEFAULT).get(0).stateDigest(), rows.get(0).stateDigest());
    }

    /**
     * Two engines that applied the same edits by different routes agree on the digest.
     *
     * <p>This is the property the feature is for, asserted at the smallest scale that can show it: one engine
     * reaches the state by committing operations, the other by being handed the finished state. If the digest
     * depended on how the state was built — insertion order of features, order of elements — these would differ,
     * and a correct replica would be reported as drift. That is the failure the browser oracle actually had.
     */
    @Test
    void twoRoutesToTheSameStateAgree() {
        VersioningEngine incremental = new VersioningEngine(new InMemoryPersistenceProvider(), 1);
        incremental.share("P", library("Dune"), LOG);
        incremental.commit("P", retitle("Dune", "Dune Messiah"), LOG);

        VersioningEngine direct = new VersioningEngine(new InMemoryPersistenceProvider(), 1);
        direct.share("P", library("Dune Messiah"), LOG);

        assertEquals(
                incremental.history("P", Branch.DEFAULT).get(1).stateDigest(),
                direct.history("P", Branch.DEFAULT).get(0).stateDigest(),
                "the same model reached two ways digested differently, so the canonicaliser is sensitive to how "
                        + "state was built rather than to what it is");
    }
}
