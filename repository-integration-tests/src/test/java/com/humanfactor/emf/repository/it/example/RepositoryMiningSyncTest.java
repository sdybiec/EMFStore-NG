package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.conflict.AlwaysTrueConflictStrategy;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.mining.MiningReport;
import com.humanfactor.emf.repository.mining.RepositoryMiner;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Branch;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's repository-mining story (spec §11): after the Gutenberg library accumulates a history,
 * a {@link RepositoryMiner} reads the stored commits and reports aggregate statistics — version count,
 * commits per author, the total change composition, and change-package sizes — the raw material for a
 * repository-analytics dashboard. It also replays a {@code ConflictDetectionStrategy} over adjacent
 * commits, the methodology the operation-based-conflict-detection paper used to compare strategies: the
 * <b>fine-grained</b> strategy reports fewer conflicts than the maximally-coarse {@code always-true}
 * baseline, because it distinguishes edits to different features of the same element.
 */
class RepositoryMiningSyncTest {

    private static final String PROJECT = "gutenberg";
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final ModelElementId writer = ModelElementId.fromString("w0");

    private VersioningEngine engine;
    private RepositoryMiner miner;

    @BeforeEach
    void accumulateHistory() {
        engine = new VersioningEngine(new InMemoryPersistenceProvider());
        miner = new RepositoryMiner(engine);

        InMemoryProject initial = new InMemoryProject();
        ModelElement b0 = ModelElement.create(book, "Book");
        b0.setAttribute("title", "Grimms' Fairy Tales");
        initial.addElement(b0);
        engine.share(PROJECT, initial, log("alice", "share the library")); // v0 (empty change package)

        // v1 (alice): retitle b0, and add a writer with a name — three operations, two of them attributes.
        ModelElement grimm = ModelElement.create(writer, "Writer");
        engine.commit(PROJECT, cp(log("alice", "add Grimm and retitle"),
                new CreateDeleteOperation(grimm, false),
                new AttributeOperation(writer, "firstName", null, "Jacob"),
                new AttributeOperation(book, "title", "Grimms' Fairy Tales", "Grimms' Fairy Tales (annotated)")),
                log("alice", "add Grimm and retitle"));

        // v2 (bob): retitle the same book — overlaps v1 on b0.title.
        engine.commit(PROJECT, cp(log("bob", "retitle b0"),
                new AttributeOperation(book, "title", "Grimms' Fairy Tales (annotated)", "Grimms' Fairy Tales (2nd ed.)")),
                log("bob", "retitle b0"));

        // v3 (carol): edit a different feature of the same book — no overlap with v2.
        engine.commit(PROJECT, cp(log("carol", "set page count"),
                new AttributeOperation(book, "pages", null, "312")),
                log("carol", "set page count"));
    }

    @Test
    void miningReportsAggregateHistoryStatistics() {
        MiningReport report = miner.mine(PROJECT, Branch.DEFAULT);

        assertEquals(4, report.versionCount()); // v0..v3
        assertEquals(Map.of("alice", 2, "bob", 1, "carol", 1), report.commitsByAuthor());

        // Total change composition across the whole history (the empty root package contributes nothing).
        assertEquals(5, report.totals().primitives());
        assertEquals(4, report.totals().attributeChanges());
        assertEquals(1, report.totals().creates());

        // Change-package sizes: v1 had three operations; the average is over the three real commits.
        assertEquals(3, report.maxChangePackageSize());
        assertEquals(5.0 / 3.0, report.averageChangePackageSize(), 1e-9);
    }

    @Test
    void fineGrainedDetectionReportsFewerConflictsThanTheCoarseBaseline() {
        // Replay each strategy over adjacent commits: (v1,v2) overlap on b0.title; (v2,v3) touch b0.title
        // then b0.pages — different features.
        int fineGrained = miner.conflictingAdjacentCommits(PROJECT, Branch.DEFAULT, new FineGrainedConflictStrategy());
        int alwaysTrue = miner.conflictingAdjacentCommits(PROJECT, Branch.DEFAULT, new AlwaysTrueConflictStrategy());

        assertEquals(1, fineGrained);       // only the real b0.title overlap
        assertEquals(2, alwaysTrue);        // the coarse baseline flags every adjacent pair
        assertTrue(fineGrained < alwaysTrue); // the paper's finding: fine-grained detection conflicts less
    }

    // ---- helpers ---------------------------------------------------------------

    private ChangePackage cp(LogMessage log, AbstractOperation... ops) {
        return new ChangePackage(List.of(ops), log);
    }

    private LogMessage log(String author, String message) {
        return new LogMessage(author, Instant.ofEpochSecond(1_700), message);
    }
}
