package com.humanfactor.emf.repository.it.emf;

import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.emf.EcoreConformance;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.validation.ConformanceFinding;
import com.humanfactor.emf.repository.validation.ConformancePolicy;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Governance for an Ecore project, <b>end to end</b>: share, upload the {@code .ecore}, commit something the
 * metamodel forbids, and see what the server does about it under each posture.
 *
 * <p>This is the test the scoping note's §8 calls "the negative case nobody will write by accident". Every other
 * test in this slice exercises a piece: the factory parses bytes, the validator finds a violation, the posture
 * decides. None of them proves the pieces are <em>connected</em> — and until ADR 0019 slice 2 they were not,
 * because {@code RepositoryService.conformanceFactory} defaulted to {@code NONE} and so the policy was never even
 * asked for an Ecore project. An empty {@code Optional} at that seam is indistinguishable from an ungoverned
 * project, which is precisely the failure mode a unit test cannot see.
 *
 * <p>Note what the server is <b>not</b> given: no {@code EPackage}, no {@code ConformanceRegistry}, no
 * per-project registration. It is handed the opaque bytes a client uploaded and a factory that understands that
 * family, and it reconstructs the validator itself (ADR 0008 Option B, ADR 0013 step 4).
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class GovernedEcoreCommitTest {

    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "governed");
    private static final String PROJECT = "library";

    private final EmfModelMapper mapper = new EmfModelMapper();

    private EPackage metamodel() throws Exception {
        URI ecoreUri = URI.createFileURI(Path.of(getClass().getResource("/models/library.ecore").toURI())
                .toAbsolutePath().toString());
        return mapper.loadMetamodel(mapper.newResourceSet(), ecoreUri).get(0);
    }

    /** A small Extended Library, mapped by the production mapper — a conformant starting state. */
    private Project seed(EPackage library) {
        XMIResource generated = GutenbergModel.generate(library, mapper.newResourceSet(library),
                URI.createURI("g.xmi"), 5);
        return mapper.toProject(generated);
    }

    /** A server that governs Ecore projects from their stored artifact, with {@code posture} for every writer. */
    private RepositoryService governed(ConformancePolicy policy) {
        return new RepositoryService(new InMemoryPersistenceProvider())
                .withConformanceFactory(new EcoreConformance())
                .withConformancePolicy(policy);
    }

    private ModelElementId firstBook(Project project) {
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.elementForReading(id);
            if (element != null && "Book".equals(element.type())) {
                return id;
            }
        }
        throw new IllegalStateException("no Book in the fixture");
    }

    /** {@code Book.pages} is an {@code EInt}; a client that puts a string there is not using generated code. */
    private static ChangePackage mistypePages(ModelElementId book, Object was) {
        return new ChangePackage(List.<AbstractOperation>of(
                new AttributeOperation(book, "pages", was, "quite a lot")), LOG);
    }

    // ---- REJECT -------------------------------------------------------------------------------------------

    @Test
    void a_non_conformant_commit_is_refused_and_no_version_is_appended() throws Exception {
        EPackage library = metamodel();
        RepositoryService service = governed(ConformancePolicy.REJECT_EVERY_WRITER);
        Project seed = seed(library);
        Version v0 = service.share(PROJECT, seed, LOG, library.getNsURI());
        service.uploadMetamodel(PROJECT, EmfMetamodels.toEcoreBundle(library));
        ModelElementId book = firstBook(seed);
        Object pages = seed.elementForReading(book).getAttribute("pages");

        ValidationException refused = assertThrows(ValidationException.class, () ->
                service.commit(PROJECT, Branch.DEFAULT, v0.id(), mistypePages(book, pages), LOG, "scripted"));

        assertTrue(refused.getMessage().contains("metamodel"), "the refusal names the metamodel: " + refused);
        assertEquals(v0.id(), service.headOf(PROJECT, Branch.DEFAULT),
                "a refused commit must leave no trace at all");
    }

    @Test
    void and_a_conformant_commit_to_the_same_governed_project_advances_the_head() throws Exception {
        EPackage library = metamodel();
        RepositoryService service = governed(ConformancePolicy.REJECT_EVERY_WRITER);
        Project seed = seed(library);
        Version v0 = service.share(PROJECT, seed, LOG, library.getNsURI());
        service.uploadMetamodel(PROJECT, EmfMetamodels.toEcoreBundle(library));
        ModelElementId book = firstBook(seed);

        Version v1 = service.commit(PROJECT, Branch.DEFAULT, v0.id(), new ChangePackage(
                List.<AbstractOperation>of(new AttributeOperation(book, "title", null, "A New Title")), LOG),
                LOG, "scripted");

        assertEquals(v1.id(), service.headOf(PROJECT, Branch.DEFAULT),
                "governance that refuses a legal write is worse than no governance");
    }

    @Test
    void and_a_project_that_uploaded_no_metamodel_is_ungoverned_however_the_policy_is_set() throws Exception {
        EPackage library = metamodel();
        RepositoryService service = governed(ConformancePolicy.REJECT_EVERY_WRITER);
        Project seed = seed(library);
        Version v0 = service.share("unshipped", seed, LOG, library.getNsURI()); // records an id, uploads nothing
        ModelElementId book = firstBook(seed);
        Object pages = seed.elementForReading(book).getAttribute("pages");

        Version v1 = service.commit("unshipped", Branch.DEFAULT, v0.id(),
                mistypePages(book, pages), LOG, "scripted");

        assertEquals(v1.id(), service.headOf("unshipped", Branch.DEFAULT),
                "with no stored schema the factory has nothing to build from, so the structural checks are all "
                        + "there is -- the same state as before this slice, and the reason an empty Optional at "
                        + "that seam needs a log line of its own");
    }

    // ---- FLAG, the default --------------------------------------------------------------------------------
    /**
     * The off-thread audit against a <b>real Ecore validator and a real mapped model</b> (ADR 0019 slice 5).
     *
     * <p>{@code ConformanceAuditTest} proves the mechanism with a stub validator; this proves the mechanism and
     * the Ecore validator work together through the one path that has both on a classpath — the examiner
     * re-resolves a committed version, rebuilds nothing it should not, and reaches the same verdict the
     * synchronous posture reaches on the same commit. Without this, "it works asynchronously" would be a claim
     * about a test double.
     */
    @Test
    void and_off_the_committing_thread_it_reaches_the_same_verdict() throws Exception {
        EPackage library = metamodel();
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newSingleThreadExecutor(
                r -> new Thread(r, "it-conformance-audit"));
        try {
            RepositoryService service = governed(ConformancePolicy.FLAG_EVERY_WRITER)
                    .withAsyncConformanceAudit(pool);
            Project seed = seed(library);
            Version v0 = service.share(PROJECT, seed, LOG, library.getNsURI());
            service.uploadMetamodel(PROJECT, EmfMetamodels.toEcoreBundle(library));
            ModelElementId book = firstBook(seed);
            Object pages = seed.elementForReading(book).getAttribute("pages");

            Version v1 = service.commit(PROJECT, Branch.DEFAULT, v0.id(),
                    mistypePages(book, pages), LOG, "scripted");

            assertTrue(service.conformanceAudit().orElseThrow()
                            .awaitQuiet(java.time.Duration.ofSeconds(30)),
                    "the audit never drained");
            assertEquals(v1.id(), service.headOf(PROJECT, Branch.DEFAULT), "FLAG still accepts");
            List<ConformanceFinding> findings = service.conformanceReport().of(PROJECT);
            assertEquals(1, findings.size(), "and still records: " + findings);
            assertEquals(v1.id(), findings.get(0).version());
            assertEquals("scripted", findings.get(0).writer().owner(),
                    "the writer survives the hop onto another thread, which is the whole point of queuing it "
                            + "rather than looking it up later");
            assertEquals("type-mismatch", findings.get(0).violations().get(0).code(),
                    findings.get(0).violations().toString());
            assertEquals("pages", findings.get(0).violations().get(0).feature());
            assertEquals(java.util.Optional.of(v1.id()),
                    service.conformanceAudit().orElseThrow().examined(PROJECT),
                    "and the audit says how far it has got, which is what makes a clean report trustworthy");
        } finally {
            pool.shutdownNow();
        }
    }


    @Test
    void under_the_default_posture_the_same_commit_lands_and_is_reported() throws Exception {
        EPackage library = metamodel();
        RepositoryService service = governed(ConformancePolicy.FLAG_EVERY_WRITER);
        Project seed = seed(library);
        Version v0 = service.share(PROJECT, seed, LOG, library.getNsURI());
        service.uploadMetamodel(PROJECT, EmfMetamodels.toEcoreBundle(library));
        ModelElementId book = firstBook(seed);
        Object pages = seed.elementForReading(book).getAttribute("pages");

        Version v1 = service.commit(PROJECT, Branch.DEFAULT, v0.id(),
                mistypePages(book, pages), LOG, "scripted");

        assertEquals(v1.id(), service.headOf(PROJECT, Branch.DEFAULT), "FLAG accepts");
        List<ConformanceFinding> findings = service.conformanceReport().of(PROJECT);
        assertEquals(1, findings.size(), "and records: " + findings);
        ConformanceFinding finding = findings.get(0);
        assertEquals(v1.id(), finding.version(), "the finding names the version, so a developer can go and look");
        assertEquals("scripted", finding.writer().owner(), "and the writer it arrived from");
        assertEquals("type-mismatch", finding.violations().get(0).code(), finding.violations().toString());
        assertEquals("pages", finding.violations().get(0).feature());
    }

    @Test
    void and_a_conformant_flagged_commit_reports_nothing() throws Exception {
        EPackage library = metamodel();
        RepositoryService service = governed(ConformancePolicy.FLAG_EVERY_WRITER);
        Project seed = seed(library);
        Version v0 = service.share(PROJECT, seed, LOG, library.getNsURI());
        service.uploadMetamodel(PROJECT, EmfMetamodels.toEcoreBundle(library));
        ModelElementId book = firstBook(seed);

        service.commit(PROJECT, Branch.DEFAULT, v0.id(), new ChangePackage(
                List.<AbstractOperation>of(new AttributeOperation(book, "title", null, "Fine")), LOG),
                LOG, "scripted");

        assertEquals(List.of(), service.conformanceReport().of(PROJECT),
                "a clean 500-element library must not generate findings -- the inherited-feature defect in "
                        + "EmfMetamodels made every element of every model report one");
        assertEquals(0, service.conformanceReport().total(PROJECT));
    }

    @Test
    void and_a_writer_the_policy_declines_to_govern_is_not_validated_at_all() throws Exception {
        EPackage library = metamodel();
        RepositoryService service = governed((writer, projectId) ->
                "trusted".equals(writer.owner())
                        ? com.humanfactor.emf.repository.validation.ConformancePosture.OFF
                        : com.humanfactor.emf.repository.validation.ConformancePosture.REJECT);
        Project seed = seed(library);
        Version v0 = service.share(PROJECT, seed, LOG, library.getNsURI());
        service.uploadMetamodel(PROJECT, EmfMetamodels.toEcoreBundle(library));
        ModelElementId book = firstBook(seed);
        Object pages = seed.elementForReading(book).getAttribute("pages");

        Version v1 = service.commit(PROJECT, Branch.DEFAULT, v0.id(),
                mistypePages(book, pages), LOG, "trusted");

        assertEquals(v1.id(), service.headOf(PROJECT, Branch.DEFAULT),
                "the per-writer policy of ADR 0019 is what makes the mixed fleet expressible: the same "
                        + "non-conformant change is refused above for 'scripted' and accepted here for "
                        + "'trusted', on one project with one stored metamodel");
        assertThrows(ValidationException.class, () -> service.commit(PROJECT, Branch.DEFAULT, v1.id(),
                mistypePages(book, "quite a lot"), LOG, "scripted"));
    }
}
