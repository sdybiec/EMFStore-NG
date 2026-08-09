package com.humanfactor.emf.repository.mining;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Branch;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RepositoryMinerTest {

    private static final String P = "proj";
    private final ModelElementId book = ModelElementId.fromString("book");

    private VersioningEngine engine;
    private RepositoryMiner miner;

    @BeforeEach
    void setUp() {
        engine = new VersioningEngine(new InMemoryPersistenceProvider());
        miner = new RepositoryMiner(engine);
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(book, "Book"));
        engine.share(P, initial, new LogMessage("alice", Instant.EPOCH, "share"));
    }

    private void commit(String author, AbstractOperation op) {
        engine.commit(P, new ChangePackage(List.of(op), new LogMessage(author, Instant.EPOCH, "m")), null);
    }

    @Test
    void reportAggregatesAuthorsAndChangeComposition() {
        commit("bob", new AttributeOperation(book, "title", null, "A"));
        commit("bob", new AttributeOperation(book, "title", "A", "B"));
        commit("carol", new AttributeOperation(book, "subtitle", null, "S"));

        MiningReport report = miner.mine(P, Branch.DEFAULT);
        assertEquals(4, report.versionCount()); // v0 + 3 commits
        assertEquals(1, report.commitsByAuthor().get("alice")); // the share
        assertEquals(2, report.commitsByAuthor().get("bob"));
        assertEquals(1, report.commitsByAuthor().get("carol"));
        assertEquals(3, report.totals().attributeChanges());
        assertEquals(1.0, report.averageChangePackageSize());
        assertEquals(1, report.maxChangePackageSize());
    }

    @Test
    void strategyDrivenConflictCountOverHistory() {
        // v1: title -> A, v2: title A -> B (adjacent, same feature/element/different value → conflict)
        commit("alice", new AttributeOperation(book, "title", null, "A"));
        commit("bob", new AttributeOperation(book, "title", "A", "B"));
        // v3: unrelated feature (no conflict with v2)
        commit("bob", new AttributeOperation(book, "subtitle", null, "S"));

        int conflicts = miner.conflictingAdjacentCommits(P, Branch.DEFAULT, new FineGrainedConflictStrategy());
        assertEquals(1, conflicts); // only (v1,v2) on the same attribute
    }
}
