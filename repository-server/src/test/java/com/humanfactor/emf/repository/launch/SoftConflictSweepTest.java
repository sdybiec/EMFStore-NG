package com.humanfactor.emf.repository.launch;

import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.observability.PerformanceMetrics;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.server.SoftConflictService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Version;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * One pass of the scheduled soft-conflict sweep (spec §8.5): what it counts, what it audits, and what it does
 * when a project cannot be checked at all.
 *
 * <h2>Why the failure path has its own test rather than being inherited from the retention sweep</h2>
 * The retention sweep already catches per-project failures and carries on, and it would be easy to call this a
 * copy of it. The two differ in what an operator reads <em>afterwards</em>. A retention pass that skipped a
 * project leaves that project's history untouched, which is discoverable later. A soft-conflict pass that
 * skipped a project still exports a violation count — and zero from a pass that checked nothing is
 * indistinguishable from zero from a clean store. So the skip has to land somewhere the clean reading cannot
 * absorb it, which is the property {@link #aProjectThatCannotBeCheckedIsCountedAndDoesNotStopTheSweep()} pins.
 */
class SoftConflictSweepTest {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final ModelElementId Y = ModelElementId.fromString("y");
    private static final LogMessage LOG = new LogMessage("u", Instant.EPOCH, "m");
    private static final List<String> OWNS = List.of("owns");

    /** A store and its engine, holding {@code proj} whose head carries a containment cycle. */
    private record Store(InMemoryPersistenceProvider provider, VersioningEngine engine) { }

    private static Store storeWithACycle() {
        InMemoryPersistenceProvider provider = new InMemoryPersistenceProvider();
        VersioningEngine engine = new VersioningEngine(provider);
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(X, "Node"));
        initial.addElement(ModelElement.create(Y, "Node"));
        engine.share("proj", initial, LOG);
        // Two commits, each legal on its own: x owns y, then y owns x. The composed head is a cycle, and
        // nothing on the commit path could have refused either half.
        engine.commit("proj", new ChangePackage(
                List.of(new MultiReferenceOperation(X, "owns", true, 0, List.of(Y))), LOG), LOG);
        engine.commit("proj", new ChangePackage(
                List.of(new MultiReferenceOperation(Y, "owns", true, 0, List.of(X))), LOG), LOG);
        return new Store(provider, engine);
    }

    private static SoftConflictService wired(VersioningEngine engine) {
        return new SoftConflictService(engine, ServerLauncher.softConflictChecker(OWNS));
    }

    private static List<String> actions(InMemoryAuditLog audit) {
        return audit.events().stream().map(AuditEvent::action).toList();
    }

    @Test
    void aPassCountsTheViolationsItFoundAndAuditsEachOne() {
        Store store = storeWithACycle();
        InMemoryAuditLog audit = new InMemoryAuditLog();
        PerformanceMetrics metrics = new PerformanceMetrics();

        ServerLauncher.sweepSoftConflicts(store.provider(), wired(store.engine()), audit, metrics);

        assertEquals(1, metrics.softConflictSweeps(), "one pass completed");
        assertTrue(metrics.softConflictViolations() > 0,
                "the cycle at the head must be counted, got " + metrics.softConflictViolations());
        assertEquals(0, metrics.softConflictSweepFailures());
        assertTrue(audit.events().stream()
                        .anyMatch(e -> e.action().equals("soft-conflict-found") && e.target().equals("proj")),
                "the violation must reach the audit trail: " + actions(audit));
    }

    /** Before any pass the gauge reads -1, so "nobody looked" cannot be read as "nothing was wrong". */
    @Test
    void theViolationGaugeStartsBelowZeroRatherThanAtZero() {
        assertEquals(-1, new PerformanceMetrics().softConflictViolations());
    }

    /**
     * The violation count is the last pass's figure, not a running total. A standing cycle found by two passes
     * is one cycle; summing it would make an un-repaired model read as an escalating incident whose rate
     * tracked the sweep interval and nothing else.
     */
    @Test
    void aSecondPassReplacesTheCountRatherThanAddingToIt() {
        Store store = storeWithACycle();
        PerformanceMetrics metrics = new PerformanceMetrics();
        SoftConflictService service = wired(store.engine());

        ServerLauncher.sweepSoftConflicts(store.provider(), service, new InMemoryAuditLog(), metrics);
        long afterOne = metrics.softConflictViolations();
        ServerLauncher.sweepSoftConflicts(store.provider(), service, new InMemoryAuditLog(), metrics);

        assertEquals(afterOne, metrics.softConflictViolations(),
                "the same standing cycle must not read as twice as much wrong the second time round");
        assertEquals(2, metrics.softConflictSweeps(), "and the passes themselves are what accumulate");
    }

    /**
     * A project whose branch head names a version that is no longer in the store — a real corruption rather
     * than a stubbed throw. It is registered <b>before</b> the project that has something to report, so a sweep
     * that abandoned the pass on the first failure would never reach the cycle at all.
     */
    @Test
    void aProjectThatCannotBeCheckedIsCountedAndDoesNotStopTheSweep() {
        InMemoryPersistenceProvider provider = new InMemoryPersistenceProvider();
        VersioningEngine engine = new VersioningEngine(provider);

        InMemoryProject empty = new InMemoryProject();
        empty.addElement(ModelElement.create(X, "Node"));
        Version root = engine.share("broken", empty, LOG);
        provider.remove("broken", root.id()); // the branch head now points at nothing

        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(X, "Node"));
        initial.addElement(ModelElement.create(Y, "Node"));
        engine.share("proj", initial, LOG);
        engine.commit("proj", new ChangePackage(
                List.of(new MultiReferenceOperation(X, "owns", true, 0, List.of(Y))), LOG), LOG);
        engine.commit("proj", new ChangePackage(
                List.of(new MultiReferenceOperation(Y, "owns", true, 0, List.of(X))), LOG), LOG);

        assertEquals(List.of("broken", "proj"), provider.projectIds(),
                "precondition: the unreadable project is swept first, or this test proves nothing about "
                        + "continuing past it");

        InMemoryAuditLog audit = new InMemoryAuditLog();
        PerformanceMetrics metrics = new PerformanceMetrics();
        ServerLauncher.sweepSoftConflicts(provider, wired(engine), audit, metrics);

        assertEquals(1, metrics.softConflictSweepFailures(), "the unreadable project is counted as unknown");
        assertTrue(audit.events().stream().anyMatch(e -> e.action().equals("soft-conflict-sweep-failed")
                        && e.target().equals("broken")),
                "and named in the audit trail: " + actions(audit));
        assertTrue(metrics.softConflictViolations() > 0,
                "the sweep continued past it and still reported the real project's cycle");
        assertEquals(1, metrics.softConflictSweeps());
    }
}
