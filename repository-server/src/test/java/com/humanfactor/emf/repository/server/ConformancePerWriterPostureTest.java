package com.humanfactor.emf.repository.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.observability.PerformanceMetrics;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.validate.ModelValidator;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.validation.ConformanceFinding;
import com.humanfactor.emf.repository.validation.ConformancePolicy;
import com.humanfactor.emf.repository.validation.ConformancePosture;
import com.humanfactor.emf.repository.validation.ConformanceRegistry;
import com.humanfactor.emf.repository.validation.ConformanceReport;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Per-writer server-side conformance, and the accept-and-flag posture that is now the default (ADR 0019, §14.1).
 *
 * <p>Two claims, and the second is the one that could be wrong in a way nothing else notices.
 *
 * <p><b>Optional per writer.</b> A project can be written by a build whose generated model code makes most
 * non-conformance unrepresentable and by a scripted client where none of that holds, at the same time. A
 * per-server or per-project switch forces one answer for both; {@link ConformancePolicy} is asked about the
 * writer, so one project can flag one and refuse the other.
 *
 * <p><b>A flagged commit must not prove its base.</b> The incremental contract is "the same violations a full
 * validation would return, <em>given a conformant base</em>", and {@code lastConformant} is the marker that
 * claims a base is conformant. Marking a version that was just reported non-conformant would make every later
 * incremental validation on that line unsound — and silently, because an incremental pass that trusts a bad
 * base returns an empty list rather than an error. That is the trap this class exists for.
 */
class ConformancePerWriterPostureTest {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final LogMessage LOG = new LogMessage("t", Instant.ofEpochSecond(1), "commit");

    /** Objects when x.name == "bad", and records which overload the server asked for. */
    private static final class Recording implements ModelValidator {

        final AtomicInteger full = new AtomicInteger();
        final AtomicInteger incremental = new AtomicInteger();

        @Override
        public List<Violation> validate(Project project) {
            full.incrementAndGet();
            return objections(project);
        }

        @Override
        public List<Violation> validate(Project resulting, ChangePackage change) {
            incremental.incrementAndGet();
            return objections(resulting);
        }

        private static List<Violation> objections(Project project) {
            ModelElement x = project.element(X);
            return x != null && "bad".equals(x.getAttribute("name"))
                    ? List.of(Violation.feature("test", X.value(), "name", "name must not be 'bad'"))
                    : List.of();
        }

        int calls() {
            return full.get() + incremental.get();
        }
    }

    private static final ModelValidator THROWS = project -> {
        throw new IllegalStateException("validator is broken");
    };

    private static Project seed() {
        InMemoryProject p = new InMemoryProject();
        ModelElement x = ModelElement.create(X, "Thing");
        x.setAttribute("name", "orig");
        p.addElement(x);
        return p;
    }

    private static ChangePackage setName(String from, String to) {
        AbstractOperation op = new AttributeOperation(X, "name", from, to);
        return new ChangePackage(List.of(op), LOG);
    }

    private static ConformanceRegistry governs(String projectId, ModelValidator validator) {
        return id -> projectId.equals(id) ? Optional.of(validator) : Optional.empty();
    }

    private static RepositoryService governed(ModelValidator validator) {
        return new RepositoryService(new InMemoryPersistenceProvider()).withConformance(governs("p", validator));
    }

    /**
     * The same, with the resolve counter wired to the <em>engine</em> as well as the service.
     *
     * <p>{@code RepositoryService.withMetrics} does not pass metrics down to the engine — the engine takes its
     * own — so a test that only calls the service's setter measures zero resolves and reads as a pass. That is how
     * the first version of {@code andAWriterThePolicyDeclinesToGovernCostsNoResolve} came to assert nothing.
     */
    private static RepositoryService governedWithMetrics(PerformanceMetrics metrics) {
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider()).withMetrics(metrics);
        return new RepositoryService(engine)
                .withConformance(governs("p", new Recording()))
                .withMetrics(metrics);
    }

    /**
     * <b>The default posture accepts a non-conformant commit and reports it.</b>
     *
     * <p>Two reasons it is the default rather than rejection. An accepted commit cannot lose an offline client's
     * session; and a refusal at the commit seam is a refusal at the merge boundary, which ADR 0013's own rule
     * permits only while every replica would refuse identically.
     */
    @Test
    void byDefaultANonConformantCommitIsAcceptedAndReported() {
        RepositoryService svc = governed(new Recording());
        Version v0 = svc.share("p", seed(), LOG);

        Version v1 = svc.commit("p", Branch.DEFAULT, v0.id(), setName("orig", "bad"), LOG, "scripted-client");

        assertEquals(v1.id(), svc.headOf("p", Branch.DEFAULT), "the flagged commit landed");
        List<ConformanceFinding> findings = svc.conformanceReport().of("p");
        assertEquals(1, findings.size());
        assertEquals(v1.id(), findings.get(0).version(), "the finding names the version that landed");
        assertEquals("scripted-client", findings.get(0).writer().owner(), "and who wrote it");
        assertEquals(1, findings.get(0).size());
        assertEquals("test", findings.get(0).violations().get(0).code());
    }

    /** Why a finding names a version instead of copying state: the history holds the evidence. */
    @Test
    void andTheVersionAFindingNamesIsStillResolvable() {
        RepositoryService svc = governed(new Recording());
        Version v0 = svc.share("p", seed(), LOG);
        Version v1 = svc.commit("p", Branch.DEFAULT, v0.id(), setName("orig", "bad"), LOG, "w");

        ConformanceFinding finding = svc.conformanceReport().of("p").get(0);

        assertEquals(v1.id(), finding.version());
        assertEquals("bad", svc.resolve("p", finding.version()).element(X).getAttribute("name"),
                "the state the finding is about can be fetched and looked at");
    }

    @Test
    void andAConformantCommitReportsNothing() {
        RepositoryService svc = governed(new Recording());
        Version v0 = svc.share("p", seed(), LOG);

        svc.commit("p", Branch.DEFAULT, v0.id(), setName("orig", "ok"), LOG, "w");

        assertTrue(svc.conformanceReport().of("p").isEmpty());
        assertEquals(0, svc.conformanceReport().total("p"));
    }

    /**
     * <b>The claim per-writer governance exists for.</b> One project, one validator, two writers, two outcomes —
     * which a per-server or per-project switch cannot express.
     */
    @Test
    void twoWritersOnOneProjectGetThePosturesThePolicyGivesThem() {
        RepositoryService svc = governed(new Recording())
                .withConformancePolicy((writer, projectId) -> "trusted".equals(writer.owner())
                        ? ConformancePosture.FLAG
                        : ConformancePosture.REJECT);
        Version v0 = svc.share("p", seed(), LOG);

        Version flagged = svc.commit("p", Branch.DEFAULT, v0.id(), setName("orig", "bad"), LOG, "trusted");

        assertThrows(ValidationException.class,
                () -> svc.commit("p", Branch.DEFAULT, flagged.id(), setName("bad", "bad"), LOG, "untrusted"));

        assertEquals(flagged.id(), svc.headOf("p", Branch.DEFAULT),
                "the trusted writer's commit stands and the untrusted one's never landed");
        List<ConformanceFinding> findings = svc.conformanceReport().of("p");
        assertEquals(1, findings.size(), "a refusal is not a finding — there is no version to name");
        assertEquals("trusted", findings.get(0).writer().owner());
    }

    /**
     * <b>OFF has to be free, and "free" means no resolve</b> — not merely no validator call.
     *
     * <p>The first version of this test asserted only that the validator was never called, and a mutation that
     * deleted the {@code posture != OFF} guard <em>survived it</em>: the validator call is guarded separately, so
     * the assertion held while the thing the guard actually protects — materialising the whole project to validate
     * it — went on happening. What OFF has to avoid is the resolve, so that is what this measures, through the
     * same counter {@code ResolvesPerCommitBenchmarkTest} is denominated in.
     *
     * <p>Relative rather than absolute: the exact resolve count is a property of the snapshot interval and the
     * commit shape, and what matters is that declining to govern costs strictly less than governing.
     */
    @Test
    void andAWriterThePolicyDeclinesToGovernCostsNoResolve() {
        PerformanceMetrics declined = new PerformanceMetrics();
        PerformanceMetrics flagged = new PerformanceMetrics();
        RepositoryService off = governedWithMetrics(declined)
                .withConformancePolicy(ConformancePolicy.UNGOVERNED);
        RepositoryService on = governedWithMetrics(flagged); // the FLAG default

        int commits = 4; // a wide snapshot interval, so an ungoverned commit has no reason to resolve at all
        Version offAt = off.share("p", seed(), LOG);
        Version onAt = on.share("p", seed(), LOG);
        for (int i = 0; i < commits; i++) {
            offAt = off.commit("p", Branch.DEFAULT, offAt.id(), setName("bad", "bad"), LOG, "w");
            onAt = on.commit("p", Branch.DEFAULT, onAt.id(), setName("bad", "bad"), LOG, "w");
        }

        long declinedResolves = declined.resolveReplayDepth().count();
        long flaggedResolves = flagged.resolveReplayDepth().count();
        assertTrue(declinedResolves < flaggedResolves,
                "declining to govern a writer resolved less than governing one did: "
                        + declinedResolves + " against " + flaggedResolves);
        assertTrue(off.conformanceReport().of("p").isEmpty(), "and reported nothing");
    }

    /** The other half of the same claim: nothing validated a writer the policy declined. */
    @Test
    void andIsNotValidatedEither() {
        Recording validator = new Recording();
        RepositoryService svc = governed(validator).withConformancePolicy(ConformancePolicy.UNGOVERNED);
        Version v0 = svc.share("p", seed(), LOG);

        svc.commit("p", Branch.DEFAULT, v0.id(), setName("orig", "bad"), LOG, "w");

        assertEquals(0, validator.calls());
        assertTrue(svc.conformanceReport().of("p").isEmpty());
    }

    /**
     * <b>The trap.</b> If a non-conformant version were marked conformant, the next commit would validate
     * incrementally against a base that does not satisfy the contract the incremental path assumes — and would
     * return an empty list rather than an error, so nothing would ever say so.
     */
    @Test
    void aFlaggedNonConformantCommitLeavesTheBaseUnproven() {
        Recording validator = new Recording();
        RepositoryService svc = governed(validator);
        Version v0 = svc.share("p", seed(), LOG);
        Version bad = svc.commit("p", Branch.DEFAULT, v0.id(), setName("orig", "bad"), LOG, "w");
        int fullAfterFirst = validator.full.get();

        svc.commit("p", Branch.DEFAULT, bad.id(), setName("bad", "ok"), LOG, "w");

        assertEquals(fullAfterFirst + 1, validator.full.get(),
                "the commit after a flagged one validates fully, not incrementally");
        assertEquals(0, validator.incremental.get());
    }

    /** The converse, which is what keeps FLAG affordable: a clean flagged commit proves its base. */
    @Test
    void andACleanFlaggedCommitDoesProveIt() {
        Recording validator = new Recording();
        RepositoryService svc = governed(validator);
        Version v0 = svc.share("p", seed(), LOG);
        Version ok = svc.commit("p", Branch.DEFAULT, v0.id(), setName("orig", "ok"), LOG, "w");

        svc.commit("p", Branch.DEFAULT, ok.id(), setName("ok", "fine"), LOG, "w");

        assertEquals(1, validator.incremental.get(), "the base was proven by the clean commit before it");
    }

    /**
     * Under FLAG the version is already appended when the validator runs, so letting an exception out would turn
     * a detection feature into a write failure.
     */
    @Test
    void aValidatorThatThrowsDoesNotTakeTheCommitWithIt() {
        RepositoryService svc = governed(THROWS);
        Version v0 = svc.share("p", seed(), LOG);

        Version v1 = svc.commit("p", Branch.DEFAULT, v0.id(), setName("orig", "bad"), LOG, "w");

        assertEquals(v1.id(), svc.headOf("p", Branch.DEFAULT));
        assertTrue(svc.conformanceReport().of("p").isEmpty(),
                "a broken validator produces no finding about the model, because it found nothing");
    }

    /**
     * The failure mode that would otherwise be invisible: a flagging server whose validator always throws
     * reports zero violations and looks exactly like a conformant project.
     */
    @Test
    void andIsCountedSeparatelySoItCannotLookLikeAConformantProject() {
        PerformanceMetrics metrics = new PerformanceMetrics();
        RepositoryService svc = governed(THROWS).withMetrics(metrics);
        Version v0 = svc.share("p", seed(), LOG);

        svc.commit("p", Branch.DEFAULT, v0.id(), setName("orig", "bad"), LOG, "w");

        assertEquals(1, metrics.conformanceValidatorFailures());
        assertEquals(0, metrics.conformanceFindings(),
                "and not counted as a finding, which is the distinction that matters");
    }

    @Test
    void andAValidationThatThrewProvesNothingEither() {
        Recording after = new Recording();
        List<ModelValidator> stage = new ArrayList<>();
        stage.add(THROWS);
        RepositoryService svc = new RepositoryService(new InMemoryPersistenceProvider())
                .withConformance(id -> "p".equals(id) ? Optional.of(stage.get(0)) : Optional.empty());
        Version v0 = svc.share("p", seed(), LOG);
        Version v1 = svc.commit("p", Branch.DEFAULT, v0.id(), setName("orig", "ok"), LOG, "w");

        stage.set(0, after);
        svc.commit("p", Branch.DEFAULT, v1.id(), setName("ok", "fine"), LOG, "w");

        assertEquals(1, after.full.get(), "a validation that threw proved nothing, so the next one is full");
        assertEquals(0, after.incremental.get());
    }

    /**
     * <b>Bounded on purpose.</b> A flagging server puts no limit on how wrong a writer can be, so the store that
     * watches it must not grow without one — and must stay truthful about what it dropped.
     */
    @Test
    void theReportCountsEveryFindingAndKeepsTheMostRecentOnes() {
        RepositoryService svc = governed(new Recording());
        Version at = svc.share("p", seed(), LOG);
        int commits = ConformanceReport.KEPT + 5;
        for (int i = 0; i < commits; i++) {
            at = svc.commit("p", Branch.DEFAULT, at.id(), setName("bad", "bad"), LOG, "w");
        }

        assertEquals(commits, svc.conformanceReport().total("p"));
        assertEquals(ConformanceReport.KEPT, svc.conformanceReport().of("p").size());
        assertEquals(5, svc.conformanceReport().dropped("p"));
        assertEquals(at.id(), svc.conformanceReport().of("p").get(ConformanceReport.KEPT - 1).version(),
                "oldest first, so the newest finding is last");
    }

    /** How an embedder makes findings durable, or gets them to a client: nothing transports them yet. */
    @Test
    void andHandsEveryFindingToAListenerBeforeTheCapCanDropIt() {
        List<ConformanceFinding> seen = new ArrayList<>();
        RepositoryService svc = governed(new Recording());
        svc.conformanceReport().addListener(seen::add);
        Version at = svc.share("p", seed(), LOG);
        int commits = ConformanceReport.KEPT + 3;
        for (int i = 0; i < commits; i++) {
            at = svc.commit("p", Branch.DEFAULT, at.id(), setName("bad", "bad"), LOG, "w");
        }

        assertEquals(commits, seen.size(), "every one, including the three the cap dropped");
    }

    @Test
    void andAListenerThatThrowsCannotFailACommitThatAlreadyHappened() {
        RepositoryService svc = governed(new Recording());
        svc.conformanceReport().addListener(finding -> {
            throw new IllegalStateException("listener is broken");
        });
        Version v0 = svc.share("p", seed(), LOG);

        Version v1 = svc.commit("p", Branch.DEFAULT, v0.id(), setName("orig", "bad"), LOG, "w");

        assertEquals(v1.id(), svc.headOf("p", Branch.DEFAULT));
        assertEquals(1, svc.conformanceReport().of("p").size());
    }
}
