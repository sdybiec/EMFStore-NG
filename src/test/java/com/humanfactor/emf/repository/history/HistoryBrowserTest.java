package com.humanfactor.emf.repository.history;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HistoryBrowserTest {

    private static final String P = "proj";
    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");

    private VersioningEngine engine;
    private HistoryBrowser browser;

    @BeforeEach
    void setUp() {
        engine = new VersioningEngine(new InMemoryPersistenceProvider());
        browser = new HistoryBrowser(engine);
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(book, "Book"));
        engine.share(P, initial, new LogMessage("alice", Instant.EPOCH, "share"));
    }

    private ChangePackage cp(String authorName, String msg, AbstractOperation... ops) {
        return new ChangePackage(List.of(ops), new LogMessage(authorName, Instant.EPOCH, msg));
    }

    @Test
    void logExposesAccountingInfoAndChangeSummary() {
        engine.commit(P, cp("bob", "set title",
                new AttributeOperation(book, "title", null, "EMF")), null);

        List<VersionInfo> log = browser.log(P, Branch.DEFAULT);
        assertEquals(2, log.size());
        VersionInfo v0 = log.get(0);
        VersionInfo v1 = log.get(1);
        assertEquals("alice", v0.author());
        assertEquals("bob", v1.author());
        assertEquals("set title", v1.message());
        assertEquals(1, v1.changes().attributeChanges());
        assertEquals(1, v1.changes().primitives());
    }

    @Test
    void diffSummarizesOperationsBetweenVersions() {
        Version v0 = engine.history(P, Branch.DEFAULT).get(0);
        // one composite (create author + set reference) + one attribute change
        AbstractOperation composite = new CompositeOperation(List.of(
                new CreateDeleteOperation(ModelElement.create(author, "Author"), false),
                new SingleReferenceOperation(book, "writtenBy", null, author)));
        engine.commit(P, cp("bob", "add author", composite), null);
        Version v1 = engine.commit(P, cp("bob", "title",
                new AttributeOperation(book, "title", null, "EMF")), null);

        Diff diff = browser.diff(P, v0.id(), v1.id());
        ChangeSummary s = diff.summary();
        assertEquals(1, s.composites());
        assertEquals(1, s.creates());
        assertEquals(1, s.referenceChanges());
        assertEquals(1, s.attributeChanges());
        assertEquals(3, s.primitives()); // create + reference + attribute
    }

    @Test
    void diffCanonizesAcrossCommitBoundaries() {
        Version v0 = engine.history(P, Branch.DEFAULT).get(0);
        // Two separate commits set the same attribute: v0→v1 (title null→"A"), then v1→v2 ("A"→"B").
        engine.commit(P, cp("bob", "first", new AttributeOperation(book, "title", null, "A")), null);
        Version v2 = engine.commit(P, cp("bob", "second", new AttributeOperation(book, "title", "A", "B")), null);

        // The diff collapses the two sequential sets into one (spec §6: concatenation AND canonization).
        Diff diff = browser.diff(P, v0.id(), v2.id());
        assertEquals(List.of(new AttributeOperation(book, "title", null, "B")), diff.operations());
        assertEquals(1, diff.summary().attributeChanges());

        // The raw getChanges primitive is unchanged — it still returns both per-version operations verbatim,
        // as sync and transport round-trips require.
        assertEquals(2, engine.getChanges(P, v0.id(), v2.id()).size());
    }

    @Test
    void diffCollapsesACreateThenDeleteAcrossCommits() {
        Version v0 = engine.history(P, Branch.DEFAULT).get(0);
        ModelElement ada = ModelElement.create(author, "Author");
        engine.commit(P, cp("bob", "add", new CreateDeleteOperation(ada, false)), null);
        Version v2 = engine.commit(P, cp("bob", "remove", new CreateDeleteOperation(ada, true)), null);

        // Created in one version, deleted in the next → the net diff over the span is empty.
        assertEquals(List.of(), browser.diff(P, v0.id(), v2.id()).operations());
        assertEquals(2, engine.getChanges(P, v0.id(), v2.id()).size(), "each version still stores its own op");
    }
}
