package com.humanfactor.emf.repository.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.validate.ModelValidator;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.validation.ConformancePolicy;
import com.humanfactor.emf.repository.validation.ConformancePosture;
import com.humanfactor.emf.repository.validation.ConformanceRegistry;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Opt-in server-side conformance at the trust boundary (ADR 0013 step 4): a commit whose resulting state violates the
 * project's schema is rejected with no version appended, so even a buggy or malicious client cannot append a
 * non-conformant version. Enforcement is per project — a project with no registered validator is unaffected — and the
 * server stays metamodel-agnostic (it holds a {@link ConformanceRegistry}, and this test supplies a plain
 * {@link ModelValidator}, standing in for any binding's validator).
 *
 * <p><b>Rejection is now a posture rather than the only behaviour</b> (ADR 0019): a governed project's default is
 * {@link ConformancePosture#FLAG}, so the test below that is about <em>refusal</em> installs
 * {@link ConformancePolicy#REJECT_EVERY_WRITER} and says so. The tests that are about which projects are governed at
 * all, and about computing the resulting state once, hold under either posture and are left alone — under FLAG the
 * validator is still called with the same state, just after the append instead of before it. What FLAG does instead
 * of refusing is {@code ConformancePerWriterPostureTest}'s subject.
 */
class ConformanceTrustBoundaryTest {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final LogMessage LOG = new LogMessage("t", Instant.ofEpochSecond(1), "commit");

    /** Objects when x.name == "bad" in the resulting state — a stand-in for any schema check. */
    private static final ModelValidator REJECTS_BAD = project -> {
        ModelElement x = project.element(X);
        if (x != null && "bad".equals(x.getAttribute("name"))) {
            return List.of(Violation.feature("test", X.value(), "name", "name must not be 'bad'"));
        }
        return List.of();
    };

    private static Project seed() {
        InMemoryProject p = new InMemoryProject();
        ModelElement x = ModelElement.create(X, "Thing");
        x.setAttribute("name", "orig");
        p.addElement(x);
        return p;
    }

    private static ChangePackage setName(String name) {
        AbstractOperation op = new AttributeOperation(X, "name", "orig", name);
        return new ChangePackage(List.of(op), LOG);
    }

    /** A registry governing only project "p". */
    private static ConformanceRegistry governs(String projectId) {
        return id -> projectId.equals(id) ? Optional.of(REJECTS_BAD) : Optional.empty();
    }

    /**
     * <b>The state the schema validated is the state that gets stored — the same object, computed once.</b>
     *
     * <p>Conformance has to validate the state the change would produce, so it applies the change package to the
     * base. The prepare then needed that same state and computed it again, from the same base, with the same
     * change package: two whole copies of the project per governed commit for one answer. On a growing library
     * that is the difference between a commit that fits in the heap and one that does not — a reported
     * 44,400-file first import died holding three such copies, of which this was the third.
     *
     * <p>Asserted by identity, because equality cannot tell the two apart: computing the same state twice from
     * the same inputs gives two objects with the same digest. Only {@code assertSame} says it was computed once.
     */
    @Test
    void theStateTheSchemaValidatedIsTheStateThatIsStored() {
        java.util.concurrent.atomic.AtomicReference<Project> validated =
                new java.util.concurrent.atomic.AtomicReference<>();
        ConformanceRegistry capturing = id -> "p".equals(id)
                ? Optional.of((ModelValidator) project -> {
                    validated.set(project);
                    return List.of();
                })
                : Optional.empty();
        // Interval 1 so every commit stores a snapshot; otherwise there is no stored state to compare against.
        RepositoryService svc = new RepositoryService(
                new VersioningEngine(new InMemoryPersistenceProvider(), 1)).withConformance(capturing);
        Version v0 = svc.share("p", seed(), LOG);

        Version v1 = svc.commit("p", Branch.DEFAULT, v0.id(), setName("ok"), LOG, "owner");

        assertNotNull(validated.get(), "the schema never ran, so this test proves nothing");
        assertNotNull(v1.snapshot(), "the interval of 1 makes every commit a snapshot");
        // stateOwned, not state: the latter hands out a defensive copy, so it can never be the same object
        // and an identity assertion against it would fail however the commit path behaved.
        assertSame(validated.get(), v1.snapshot().stateOwned(),
                "the resulting state was computed twice: once to validate and once to store");
        assertEquals("ok", v1.snapshot().stateOwned().element(X).getAttribute("name"),
                "and what was stored is the state the change produces, not the base");
    }

    @Test
    void andAnUngovernedCommitStillStoresTheStateTheChangeProduces() {
        // The other arm of the same choice: with no schema there is nothing to have computed the state, so the
        // engine advances the base itself -- lazily, since a commit that stores no snapshot needs no state.
        RepositoryService svc = new RepositoryService(
                new VersioningEngine(new InMemoryPersistenceProvider(), 1)).withConformance(governs("p"));
        Version v0 = svc.share("q", seed(), LOG);

        Version v1 = svc.commit("q", Branch.DEFAULT, v0.id(), setName("ok"), LOG, "owner");

        assertNotNull(v1.snapshot(), "the interval of 1 makes every commit a snapshot");
        assertEquals("ok", v1.snapshot().stateOwned().element(X).getAttribute("name"));
    }

    @Test
    void aNonConformantCommitIsRejectedAndNoVersionIsAppended() {
        RepositoryService svc = new RepositoryService(new InMemoryPersistenceProvider())
                .withConformance(governs("p"))
                .withConformancePolicy(ConformancePolicy.REJECT_EVERY_WRITER);
        Version v0 = svc.share("p", seed(), LOG);

        assertThrows(ValidationException.class,
                () -> svc.commit("p", Branch.DEFAULT, v0.id(), setName("bad"), LOG, "owner"));

        assertEquals(v0.id(), svc.headOf("p", Branch.DEFAULT), "the rejected commit left the head untouched");
    }

    @Test
    void aConformantCommitToaGovernedProjectSucceeds() {
        RepositoryService svc = new RepositoryService(new InMemoryPersistenceProvider()).withConformance(governs("p"));
        Version v0 = svc.share("p", seed(), LOG);

        Version v1 = svc.commit("p", Branch.DEFAULT, v0.id(), setName("ok"), LOG, "owner");

        assertEquals(v1.id(), svc.headOf("p", Branch.DEFAULT), "the conformant commit advanced the head");
    }

    @Test
    void anUngovernedProjectIsUnaffected() {
        // The registry governs "p" only; project "q" is not schema-governed, so the same violating change commits.
        RepositoryService svc = new RepositoryService(new InMemoryPersistenceProvider()).withConformance(governs("p"));
        Version v0 = svc.share("q", seed(), LOG);

        Version v1 = svc.commit("q", Branch.DEFAULT, v0.id(), setName("bad"), LOG, "owner");

        assertEquals(v1.id(), svc.headOf("q", Branch.DEFAULT), "an ungoverned project accepts the change");
    }

    @Test
    void withNoRegistryTheServerStaysAgnostic() {
        RepositoryService svc = new RepositoryService(new InMemoryPersistenceProvider()); // default EMPTY
        Version v0 = svc.share("p", seed(), LOG);

        Version v1 = svc.commit("p", Branch.DEFAULT, v0.id(), setName("bad"), LOG, "owner");

        assertEquals(v1.id(), svc.headOf("p", Branch.DEFAULT), "no registry => no schema enforcement");
    }
}
