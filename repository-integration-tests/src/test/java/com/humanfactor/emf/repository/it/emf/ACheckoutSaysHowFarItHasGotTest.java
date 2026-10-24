package com.humanfactor.emf.repository.it.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspaceProject;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * A checkout reports both halves of its wait, through the whole stack (S-09, T-14.45).
 *
 * <h2>Why this is in the integration module</h2>
 *
 * <p>Because the claim spans three modules that cannot see each other, which is
 * {@code ACheckoutStaysLazyWhileItIsMappedTest}'s reason next door. The counter is established in
 * {@code repository-clientkit-emf}, carried by {@code repository-cli}'s in-process binding, and consumed by
 * {@code repository-server}'s codec — and {@code repository-server} cannot see {@code repository-client} at all
 * (ADR 0001), which is the whole reason {@code WorkCounter} sits in {@code repository-core}. Each tier proves its
 * own half: {@code TheDecodeSaysHowFarItHasGotTest} that the codec counts and
 * {@code ProgressSinkTest} that the adapter names. Only a test with all of them on its classpath can show that a
 * bar actually moves.
 *
 * <h2>Two tasks, and why the second does not count for itself</h2>
 *
 * <p>Sonoteca's spike split a 25-second open into a decode inside Vellum (53–72% of the samples) and an EMF
 * materialisation (26–45%). One bar across both would stall at the handover, so there are two. The second takes
 * its denominator from the first rather than walking the project to count it, because {@code Project} offers
 * {@code elementIds()} and no size — and a pre-walk of a quarter of a million ids whose only output is a
 * denominator is the kind of cost a progress bar must not add to the wait it describes.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ACheckoutSaysHowFarItHasGotTest {

    private static final LogMessage LOG = new LogMessage("tester", Instant.parse("2026-01-01T00:00:00Z"), "m");

    /** The Gutenberg fixture at 500 books, whose element count the sibling test pins. */
    private static final int BOOKS = 500;
    private static final int ELEMENTS = 576;

    private static int dbSeq;

    private final EmfModelMapper mapper = new EmfModelMapper();

    @Test
    void both_phases_report_and_the_second_knows_its_total() throws Exception {
        EPackage library = libraryMetamodel();
        Recording sink = new Recording();
        ServerConnection conn = sharing(library, BOOKS);

        try (EmfWorkspaceProject checked = EmfWorkspace.of(conn).reportingTo(sink).checkout("library", library)) {
            assertEquals("library", checked.projectId(), "the reported checkout produced the project");
        }

        assertEquals(List.of("Reading the project", "Building the model"), sink.begun,
                "two tasks in that order: the decode is 53-72% of the wait and the EMF materialisation the rest, "
                        + "and a bar that starts the second before the first ends is one bar lying about two costs");
        assertEquals(ELEMENTS, sink.totalFor("Reading the project"),
                "the decode's denominator is the element count the blob states");
        assertEquals(ELEMENTS, sink.totalFor("Building the model"),
                "and the materialisation's is the same number, carried across rather than recounted");
        assertEquals(ELEMENTS, sink.workedUnderTask("Reading the project"),
                "and the decode counted up to its own total, so the first bar reaches the end");
    }

    @Test
    void and_a_checkout_nobody_is_watching_still_works() throws Exception {
        // ProgressSink.NONE is the default, so an unreported checkout is the ordinary case rather than a
        // configuration -- and the five layers between the workspace and the codec must carry no null for it.
        EPackage library = libraryMetamodel();
        ServerConnection conn = sharing(library, BOOKS);

        try (EmfWorkspaceProject checked = EmfWorkspace.of(conn).checkout("library", library)) {
            assertFalse(checked.resource().getContents().isEmpty(),
                    "an unreported checkout still produced a resource with the library in it");
        }
    }

    // ------------------------------------------------------------------ helpers

    /** What the sink was told, task by task. */
    private static final class Recording implements ProgressSink {

        private final List<String> begun = new ArrayList<>();
        private final List<Integer> totals = new ArrayList<>();
        private final List<Integer> worked = new ArrayList<>();

        @Override
        public void begin(String task, int total) {
            begun.add(task);
            totals.add(total);
            worked.add(0);
        }

        @Override
        public void worked(int units) {
            if (!worked.isEmpty()) {
                worked.set(worked.size() - 1, worked.get(worked.size() - 1) + units);
            }
        }

        int totalFor(String task) {
            return totals.get(begun.indexOf(task));
        }

        int workedUnderTask(String task) {
            return worked.get(begun.indexOf(task));
        }
    }

    /**
     * A server holding the Gutenberg library, reached in process so the counter can cross into the decode.
     *
     * <p>The store is H2 rather than {@link com.humanfactor.emf.repository.server.persistence
     * .InMemoryPersistenceProvider} deliberately. The in-memory provider hands the checkout back the very
     * {@code Version} object it was given, so there is no blob and no decode — the first attempt at this test
     * recorded only "Building the model", which is exactly right for a store that never encodes anything and
     * says nothing about the wait S-09 measured. A durable store is what a real checkout reads, and decoding its
     * blob is the 53-72% this seam exists to report.
     */
    private ServerConnection sharing(EPackage library, int books) {
        ResourceSet resourceSet = mapper.newResourceSet(library);
        XMIResource generated = GutenbergModel.generate(library, resourceSet,
                URI.createURI("gutenberg.xmi"), books);
        Project project = mapper.toProject(generated);
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:progress" + dbSeq++ + ";DB_CLOSE_DELAY=-1");
        RepositoryService service = new RepositoryService(new JdbcPersistenceProvider(ds));
        service.share("library", project, LOG);
        return InProcessServerConnection.of(service);
    }

    private EPackage libraryMetamodel() throws Exception {
        ResourceSet metaSet = mapper.newResourceSet();
        URI ecoreUri = URI.createFileURI(Path.of(getClass().getResource("/models/library.ecore").toURI())
                .toAbsolutePath().toString());
        return mapper.loadMetamodel(metaSet, ecoreUri).get(0);
    }
}
