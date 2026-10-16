package com.humanfactor.emf.repository.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;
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
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.validate.ConformanceDryRun;
import com.humanfactor.emf.repository.validate.ModelValidator;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.validation.ConformancePolicy;
import com.humanfactor.emf.repository.validation.ConformancePosture;
import com.humanfactor.emf.repository.validation.ConformanceRegistry;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * <b>"Would this commit be accepted?" — asked before pushing, answered without writing anything.</b>
 *
 * <h2>What this is for</h2>
 *
 * <p>{@code REJECT} refuses a non-conformant commit with no state change, which is correct and, for a client that
 * has been editing offline, brutal: a session's work is pushed and bounced, and the client finds out only then
 * that an edit from twenty minutes ago put a string where an {@code EInt} belongs. The dry run turns that into a
 * question it can ask while it can still act on the answer, and the answer comes from the server's own validator
 * rather than a second opinion that might disagree.
 *
 * <h2>Why so many tests are about what the answer <em>means</em></h2>
 *
 * <p>An empty violation list is not one fact. It can mean "the schema says this is fine", or "no validator covers
 * this project", or "this writer is not governed" — and a client that reads the second or third as the first ships
 * a violation believing it was checked. That is the same lower-bound trap slice 5's backlog has, so the verdict
 * carries {@code governed} and {@code enforced} beside the list, and the tests below pin each reading separately.
 *
 * <p>The other group is about what a dry run must <b>not</b> do. It validates a state that was never appended, so
 * it must leave no watermark, no finding and no counter behind — a dry run that proved a base would let a client
 * make the server trust a state it never committed, which is the one way this could be worse than not existing.
 */
class ConformanceDryRunTest {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final LogMessage LOG = new LogMessage("t", Instant.ofEpochSecond(1), "commit");
    private static final String P = "p";
    private static final String OWNER = "owner";

    /** Objects to a name starting with "bad"; records which overload ran and can be made to throw. */
    private static final class Recording implements ModelValidator {

        final AtomicInteger full = new AtomicInteger();
        final AtomicInteger incremental = new AtomicInteger();
        volatile boolean throwing;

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

        private List<Violation> objections(Project project) {
            if (throwing) {
                throw new IllegalStateException("this validator cannot answer");
            }
            ModelElement x = project.element(X);
            Object name = x == null ? null : x.getAttribute("name");
            return name instanceof String s && s.startsWith("bad")
                    ? List.of(Violation.feature("test", X.value(), "name", "name must not start with 'bad'"))
                    : List.of();
        }
    }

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

    private static ConformanceRegistry governs(ModelValidator validator) {
        return id -> P.equals(id) ? Optional.of(validator) : Optional.empty();
    }

    private static RepositoryService service(PersistenceProvider store, ModelValidator validator,
                                             ConformancePolicy policy) {
        RepositoryService s = new RepositoryService(store);
        return validator == null ? s : s.withConformance(governs(validator)).withConformancePolicy(policy);
    }

    private static VersionId start(RepositoryService service) {
        Version v0 = service.share(P, seed(), LOG, "mm:1");
        service.uploadMetamodel(P, "schema-A".getBytes(StandardCharsets.UTF_8));
        return v0.id();
    }

    // ---- the three readings of an empty list ----------------------------------------------------------------

    @Test
    void aProjectNobodyGovernsAnswersUngovernedRatherThanClean() {
        RepositoryService service = service(new InMemoryPersistenceProvider(), null, null);
        VersionId v0 = start(service);

        ConformanceDryRun verdict = service.dryRunConformance(P, Branch.DEFAULT, v0, setName("orig", "bad"), OWNER);

        assertFalse(verdict.governed(),
                "nothing checked this, and a client that reads an empty violation list as 'conformant' ships the "
                        + "violation believing it was validated");
        assertTrue(verdict.violations().isEmpty());
        assertTrue(verdict.wouldBeAccepted(), "and it would be accepted, because nothing would refuse it");
        assertFalse(verdict.wouldBeFlagged());
    }

    @Test
    void aGovernedProjectWhoseWriterIsOffAlsoAnswersUngoverned() {
        Recording validator = new Recording();
        RepositoryService service = service(new InMemoryPersistenceProvider(), validator,
                (writer, projectId) -> ConformancePosture.OFF);
        VersionId v0 = start(service);

        ConformanceDryRun verdict = service.dryRunConformance(P, Branch.DEFAULT, v0, setName("orig", "bad"), OWNER);

        assertFalse(verdict.governed(),
                "the project has a validator, but nothing would check THIS writer's commit -- so reporting "
                        + "violations would describe a server that does not exist");
        assertEquals(0, validator.full.get() + validator.incremental.get(),
                "and the validator is not even asked, so OFF stays as cheap here as it is on the commit path");
    }

    @Test
    void underRejectAViolationMeansItWouldBeRefused() {
        Recording validator = new Recording();
        RepositoryService service = service(new InMemoryPersistenceProvider(), validator,
                ConformancePolicy.REJECT_EVERY_WRITER);
        VersionId v0 = start(service);

        ConformanceDryRun verdict = service.dryRunConformance(P, Branch.DEFAULT, v0, setName("orig", "bad"), OWNER);

        assertTrue(verdict.governed());
        assertTrue(verdict.enforced());
        assertEquals(1, verdict.violations().size(), verdict.violations().toString());
        assertEquals("name", verdict.violations().get(0).feature(),
                "and it names the feature, so a client can put the message on the field the user is editing -- "
                        + "which is the whole point of answering before the commit rather than after");
        assertFalse(verdict.wouldBeAccepted());
        assertFalse(verdict.wouldBeFlagged(), "it would not be flagged, it would be refused");
    }

    @Test
    void underFlagTheSameViolationWouldBeAcceptedAndRecorded() {
        Recording validator = new Recording();
        RepositoryService service = service(new InMemoryPersistenceProvider(), validator,
                ConformancePolicy.FLAG_EVERY_WRITER);
        VersionId v0 = start(service);

        ConformanceDryRun verdict = service.dryRunConformance(P, Branch.DEFAULT, v0, setName("orig", "bad"), OWNER);

        assertTrue(verdict.governed());
        assertFalse(verdict.enforced());
        assertEquals(1, verdict.violations().size());
        assertTrue(verdict.wouldBeAccepted(), "FLAG accepts");
        assertTrue(verdict.wouldBeFlagged(),
                "and records, which a client should usually treat as its own failure even though the server does "
                        + "not -- otherwise it ships the violation and leaves the finding for someone else");
    }

    @Test
    void aConformantChangeUnderRejectWouldBeAccepted() {
        Recording validator = new Recording();
        RepositoryService service = service(new InMemoryPersistenceProvider(), validator,
                ConformancePolicy.REJECT_EVERY_WRITER);
        VersionId v0 = start(service);

        ConformanceDryRun verdict = service.dryRunConformance(P, Branch.DEFAULT, v0, setName("orig", "fine"), OWNER);

        assertTrue(verdict.governed(), "it was checked");
        assertTrue(verdict.violations().isEmpty());
        assertTrue(verdict.wouldBeAccepted());
        assertFalse(verdict.wouldBeFlagged());
    }

    @Test
    void itIsTheVerdictOnTheRESULTINGStateRatherThanTheBase() {
        Recording validator = new Recording();
        RepositoryService service = service(new InMemoryPersistenceProvider(), validator,
                ConformancePolicy.REJECT_EVERY_WRITER);
        VersionId v0 = start(service);

        // The base is conformant and the change makes it not, which is the only interesting direction: a dry run
        // that validated the base would call every change clean.
        assertFalse(service.dryRunConformance(P, Branch.DEFAULT, v0, setName("orig", "bad"), OWNER)
                .wouldBeAccepted());
        // And the reverse: a change that does not introduce a violation is clean even though it rewrites the
        // same feature.
        assertTrue(service.dryRunConformance(P, Branch.DEFAULT, v0, setName("orig", "ok"), OWNER)
                .wouldBeAccepted());
    }

    // ---- what a dry run must not do -------------------------------------------------------------------------

    @Test
    void itWritesNothingAtAll() {
        PersistenceProvider store = new InMemoryPersistenceProvider();
        Recording validator = new Recording();
        PerformanceMetrics metrics = new PerformanceMetrics();
        RepositoryService service = service(store, validator, ConformancePolicy.FLAG_EVERY_WRITER)
                .withMetrics(metrics);
        VersionId v0 = start(service);

        service.dryRunConformance(P, Branch.DEFAULT, v0, setName("orig", "bad"), OWNER);
        service.dryRunConformance(P, Branch.DEFAULT, v0, setName("orig", "fine"), OWNER);

        assertEquals(v0, service.headOf(P, Branch.DEFAULT), "no version was appended");
        assertEquals(0, service.conformanceReport().total(P),
                "and no finding: nothing was accepted, so there is nothing to report about a writer");
        assertEquals(0, metrics.conformanceFindings(), "nor a counter, for the same reason");
        assertTrue(store.conformanceWatermark(P).isEmpty(),
                "and above all no watermark. The clean run validated a state that was never appended, so there is "
                        + "no version to vouch for -- and a dry run that proved a base would let a client make the "
                        + "server trust state it never committed, which is the one way this could be worse than "
                        + "not existing");
    }

    @Test
    void itAlwaysValidatesFullyEvenWithAProvenBaseAvailable() {
        PersistenceProvider store = new InMemoryPersistenceProvider();
        Recording validator = new Recording();
        RepositoryService service = service(store, validator, ConformancePolicy.REJECT_EVERY_WRITER);
        VersionId v0 = start(service);
        // A real commit first, so the watermark names v1 and the incremental path is genuinely available.
        Version v1 = service.commit(P, Branch.DEFAULT, v0, setName("orig", "first"), LOG, OWNER);
        assertTrue(store.conformanceWatermark(P).isPresent(), "the base is proven");
        validator.full.set(0);
        validator.incremental.set(0);

        service.dryRunConformance(P, Branch.DEFAULT, v1.id(), setName("first", "second"), OWNER);

        assertEquals(1, validator.full.get(),
                "the incremental contract is 'the violations the change introduces, GIVEN a conformant base' -- "
                        + "and not knowing that is why the caller is asking. Taking the shortcut would answer a "
                        + "different question, and the saving would land on the one call where being right matters "
                        + "most");
        assertEquals(0, validator.incremental.get());
    }

    @Test
    void aValidatorThatThrowsIsPropagatedRatherThanReportedClean() {
        Recording validator = new Recording();
        validator.throwing = true;
        RepositoryService service = service(new InMemoryPersistenceProvider(), validator,
                ConformancePolicy.REJECT_EVERY_WRITER);
        VersionId v0 = start(service);

        assertThrows(IllegalStateException.class,
                () -> service.dryRunConformance(P, Branch.DEFAULT, v0, setName("orig", "bad"), OWNER));
        // On the commit path the same throw is swallowed and counted, because the version already exists and an
        // exception there would turn detection into a write failure. Here there is no commit to protect and the
        // caller asked a direct question, so answering "clean" when nothing could answer at all would be a lie
        // it would act on.
    }

    @Test
    void aCleanDryRunDoesNotStopTheRealCommitBeingRefused() {
        Recording validator = new Recording();
        RepositoryService service = service(new InMemoryPersistenceProvider(), validator,
                ConformancePolicy.REJECT_EVERY_WRITER);
        VersionId v0 = start(service);
        assertTrue(service.dryRunConformance(P, Branch.DEFAULT, v0, setName("orig", "fine"), OWNER)
                .wouldBeAccepted());

        // Someone else commits, so the base the verdict was about is no longer the head.
        service.commit(P, Branch.DEFAULT, v0, setName("orig", "elsewhere"), LOG, "other");

        assertThrows(com.humanfactor.emf.repository.api.CommitRejectedException.class,
                () -> service.commit(P, Branch.DEFAULT, v0, setName("orig", "fine"), LOG, OWNER),
                "a verdict is about one hypothetical state, not a promise about the next commit. The head moving, "
                        + "the artifact being replaced and the posture changing can each make it stale, so a client "
                        + "still has to handle the refusal");
    }

    // ---- the seam ------------------------------------------------------------------------------------------

    @Test
    void anEndpointThatCannotValidateSaysSoRatherThanAnsweringUngoverned() {
        RepositoryEndpoint cannot = new RepositoryEndpoint() {
            @Override
            public Version commit(String projectId, String branch, VersionId expectedBase,
                                  ChangePackage changePackage, LogMessage log, String owner) {
                throw new UnsupportedOperationException();
            }

            @Override
            public VersionId headOf(String projectId, String branch) {
                throw new UnsupportedOperationException();
            }

            @Override
            public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
                throw new UnsupportedOperationException();
            }

            @Override
            public com.humanfactor.emf.repository.api.LockToken acquireLock(String projectId, String owner) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void releaseLock(String projectId, com.humanfactor.emf.repository.api.LockToken token) {
                throw new UnsupportedOperationException();
            }
        };

        UnsupportedOperationException refused = assertThrows(UnsupportedOperationException.class,
                () -> cannot.dryRunConformance(P, Branch.DEFAULT, VersionId.of("v"), setName("a", "b"), OWNER));

        assertTrue(refused.getMessage().contains("hypothetical"),
                "the default declines rather than returning UNGOVERNED. A client that believes it pre-flighted "
                        + "its commit and did not is worse off than one that knows it cannot: " + refused);
    }

    @Test
    void thePostureIsChosenForTheWriterAskingRatherThanForTheProject() {
        Recording validator = new Recording();
        RepositoryService service = service(new InMemoryPersistenceProvider(), validator,
                (writer, projectId) ->
                        "strict".equals(writer.owner()) ? ConformancePosture.REJECT : ConformancePosture.FLAG);
        VersionId v0 = start(service);

        assertTrue(service.dryRunConformance(P, Branch.DEFAULT, v0, setName("orig", "bad"), "strict").enforced(),
                "the strict writer is told it would be refused");
        assertFalse(service.dryRunConformance(P, Branch.DEFAULT, v0, setName("orig", "bad"), "lax").enforced(),
                "and the lax one that it would be accepted and flagged -- the posture is per writer, so the "
                        + "answer has to be too");
    }
}
