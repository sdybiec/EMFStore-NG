package com.humanfactor.emf.repository.observability;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.CommitRejectedException;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** First metrics slice wired into the server: replay depth reflects snapshot spacing; stale commits count. */
class PerformanceMetricsInstrumentationTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");

    private static LogMessage log() { return new LogMessage("t", Instant.parse("2026-01-01T00:00:00Z"), "m"); }

    private static InMemoryProject book(String title) {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement e = new InMemoryModelElement(BOOK, "Book");
        e.setAttribute("title", title);
        p.addElement(e);
        return p;
    }

    private static ChangePackage retitle(String from, String to) {
        return new ChangePackage(List.of(new AttributeOperation(BOOK, "title", from, to)), log());
    }

    @Test void replayDepthReflectsSnapshotInterval() {
        // Wide interval: only v0 is snapshotted, so materializing v3 replays v1..v3.
        PerformanceMetrics deep = new PerformanceMetrics();
        VersioningEngine wide = new VersioningEngine(new InMemoryPersistenceProvider(), 1000).withMetrics(deep);
        RepositoryService s1 = new RepositoryService(wide).withMetrics(deep);
        Version v0 = s1.share("proj", book("a"), log());
        Version v1 = s1.commit("proj", Branch.DEFAULT, v0.id(), retitle("a", "b"), log(), "o");
        Version v2 = s1.commit("proj", Branch.DEFAULT, v1.id(), retitle("b", "c"), log(), "o");
        Version v3 = s1.commit("proj", Branch.DEFAULT, v2.id(), retitle("c", "d"), log(), "o");
        wide.resolve("proj", v3.id());
        assertTrue(deep.peakReplayDepth() >= 3, "a wide snapshot interval replays many versions");

        // Snapshot every version: materializing any version replays nothing.
        PerformanceMetrics shallow = new PerformanceMetrics();
        VersioningEngine tight = new VersioningEngine(new InMemoryPersistenceProvider(), 1).withMetrics(shallow);
        RepositoryService s2 = new RepositoryService(tight).withMetrics(shallow);
        Version w0 = s2.share("proj", book("a"), log());
        Version w1 = s2.commit("proj", Branch.DEFAULT, w0.id(), retitle("a", "b"), log(), "o");
        Version w2 = s2.commit("proj", Branch.DEFAULT, w1.id(), retitle("b", "c"), log(), "o");
        tight.resolve("proj", w2.id());
        assertEquals(0, shallow.peakReplayDepth(), "snapshot-every-version replays nothing");
    }

    @Test void staleBaseRejectionsAreCounted() {
        PerformanceMetrics m = new PerformanceMetrics();
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), 5).withMetrics(m);
        RepositoryService service = new RepositoryService(engine).withMetrics(m);
        Version v0 = service.share("proj", book("a"), log());
        service.commit("proj", Branch.DEFAULT, v0.id(), retitle("a", "b"), log(), "o");  // v1, succeeds

        assertThrows(CommitRejectedException.class, () ->
                service.commit("proj", Branch.DEFAULT, v0.id(), retitle("a", "z"), log(), "o")); // stale base

        assertTrue(m.commits() >= 1);
        assertEquals(1, m.staleBaseRejections());
        assertTrue(m.staleBaseRejectionRatio() > 0);
    }
}
