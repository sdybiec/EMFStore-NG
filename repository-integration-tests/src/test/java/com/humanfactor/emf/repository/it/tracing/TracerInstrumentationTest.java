package com.humanfactor.emf.repository.it.tracing;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.tracing.RecordingTracer;
import com.humanfactor.emf.repository.tracing.TraceContext;
import com.humanfactor.emf.repository.tracing.Tracer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@link RepositoryService} emits the expected span tree through the {@link Tracer} seam
 * (production-readiness PROD-07): a commit produces a {@code commit} span with nested
 * criticalSection/validate/append children sharing one trace, a checkout produces a {@code checkout} span,
 * and a rejected commit records the error on its span.
 */
class TracerInstrumentationTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");
    private final RecordingTracer tracer = new RecordingTracer();

    @AfterEach
    void clear() {
        TraceContext.set(null);
    }

    private RepositoryService service() {
        return new RepositoryService(new InMemoryPersistenceProvider()).withTracer(tracer);
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, title)), log);
    }

    @Test
    void commitEmitsaNestedSpanTreeInOneTrace() {
        RepositoryService svc = service();
        Version v0 = svc.share("lib", bookProject(), log);
        tracer.clear();

        svc.commit("lib", Branch.DEFAULT, v0.id(), retitle("EMF"), log);

        RecordingTracer.Recorded commit = tracer.span("commit");
        RecordingTracer.Recorded critical = tracer.span("commit.criticalSection");
        RecordingTracer.Recorded validate = tracer.span("commit.validate");
        RecordingTracer.Recorded append = tracer.span("commit.append");
        assertNotNull(commit);
        assertNotNull(critical);
        assertNotNull(validate);
        assertNotNull(append);

        // One trace, correctly nested: commit ← criticalSection ← {validate, append}.
        assertEquals(commit.traceId(), append.traceId());
        assertEquals(commit.spanId(), critical.parentSpanId());
        assertEquals(critical.spanId(), validate.parentSpanId());
        assertEquals(critical.spanId(), append.parentSpanId());

        // Attributes carry ids/counts, never content.
        assertEquals("lib", commit.attributes().get("project"));
        assertEquals("1", commit.attributes().get("ops"));
        assertTrue(commit.ended());
    }

    @Test
    void checkoutEmitsaSpan() {
        RepositoryService svc = service();
        svc.share("lib", bookProject(), log);
        tracer.clear();

        svc.checkout("lib", Branch.DEFAULT);

        RecordingTracer.Recorded checkout = tracer.span("checkout");
        assertNotNull(checkout);
        assertEquals("lib", checkout.attributes().get("project"));
    }

    @Test
    void aRejectedCommitRecordsTheErrorOnItsSpan() {
        RepositoryService svc = service();
        Version v0 = svc.share("lib", bookProject(), log);
        svc.commit("lib", Branch.DEFAULT, v0.id(), retitle("first"), log); // advances head
        tracer.clear();

        // Stale base → CommitRejectedException; the commit span must capture it.
        assertThrows(CommitRejectedException.class,
                () -> svc.commit("lib", Branch.DEFAULT, v0.id(), retitle("stale"), log));

        RecordingTracer.Recorded commit = tracer.span("commit");
        assertNotNull(commit);
        assertNotNull(commit.error());
        assertTrue(commit.error() instanceof CommitRejectedException);
        assertTrue(commit.ended()); // ended even on the error path
    }

    @Test
    void theNoopTracerIsTheHarmlessDefault() {
        // No withTracer → Tracer.NOOP; operations still work, nothing recorded.
        RepositoryService svc = new RepositoryService(new InMemoryPersistenceProvider());
        Version v0 = svc.share("lib", bookProject(), log);
        VersionId v1 = svc.commit("lib", Branch.DEFAULT, v0.id(), retitle("EMF"), log).id();
        assertEquals(v1, svc.checkout("lib", Branch.DEFAULT).version());
    }
}
