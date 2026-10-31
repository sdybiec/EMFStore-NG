package com.humanfactor.emf.repository.it.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspaceProject;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * A share reports both halves of its wait — and over the transport the checkout's counter cannot use.
 *
 * <h2>The inversion, which is the point of this file existing beside the checkout's</h2>
 *
 * {@code ACheckoutSaysHowFarItHasGotTest} reaches its server <b>in process</b>, because a checkout's cost is the
 * server's decode and only an in-process binding can carry a counter into it; over HTTP the response arrives in
 * one piece and that test's own sibling records why inventing units from the bytes would be a bar that finishes
 * in half a second.
 *
 * <p>A share is the mirror image. Its cost is the encode of the whole project graph, and
 * {@code RepositoryHttpClient.share} runs that encode <b>in the client</b> — so here it is the HTTP binding
 * that can report and the in-process one that cannot, because in-process hands the {@code Project} straight to
 * the service and the encode happens past the call. Both bindings are therefore driven below, and the
 * assertions differ on purpose.
 *
 * <h2>Two tasks again, and a denominator that arrives late</h2>
 *
 * The second phase was already instrumented — {@code build} begins "Building the model" against an element
 * total — and the share path used to hand it {@code NONE} and {@code UNKNOWN}, so publishing a large project
 * reported nothing while the identical materialisation on the checkout path reported twice.
 *
 * <p>Phase one states no total, deliberately: {@code Project} offers {@code elementIds()} and no size, and a
 * pre-walk whose only output is a denominator is the cost a progress bar must not add to the wait it describes.
 * It counts per element instead, so <b>the tally is the element count by the time the share returns</b>, and
 * that is what phase two takes as its total. The checkout reaches the same place from the other end, reading the
 * number the decode states.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AShareSaysHowFarItHasGotTest {

    /** The Gutenberg fixture at 500 books, whose element count the checkout test next door pins. */
    private static final int BOOKS = 500;
    private static final int ELEMENTS = 576;

    private final EmfModelMapper mapper = new EmfModelMapper();

    @Test
    void over_http_both_phases_report_and_the_second_takes_its_total_from_the_first() throws Exception {
        EPackage library = libraryMetamodel();
        Project seed = gutenberg(library, BOOKS);
        Recording sink = new Recording();

        try (ServerLauncher.Node node = ServerLauncher.launch(plainHttp())) {
            ServerConnection conn = overHttp(node);
            try (EmfWorkspaceProject shared = EmfWorkspace.of(conn).reportingTo(sink)
                    .share("library", seed, library, "initial import")) {
                assertEquals("library", shared.projectId(), "the reported share produced the project");
            }
        }

        assertEquals(List.of("Publishing the project", "Building the model"), sink.begun,
                "two tasks in that order: the encode of the graph and then the EMF materialisation over it, and "
                        + "a bar that starts the second before the first ends is one bar lying about two costs");
        assertEquals(ProgressSink.UNKNOWN, sink.totalFor("Publishing the project"),
                "the encode states no denominator -- Project has no size() and the only way to one is a "
                        + "pre-walk of every id whose sole output is that number, so honest indeterminate is "
                        + "the answer rather than a percentage the reader cannot check");
        assertEquals(ELEMENTS, sink.workedUnderTask("Publishing the project"),
                "and it counted one unit per element, which is the whole project");
        assertEquals(ELEMENTS, sink.totalFor("Building the model"),
                "so the materialisation has a real total, tallied from what phase one reported rather than "
                        + "recounted from the project");
    }

    /**
     * <b>The control that makes the indeterminate fallback non-vacuous.</b>
     *
     * <p>In process there is no client-side encode to count, so the counter is never called and
     * {@code ProgressSink.counting} never begins a task — one bar, not two. What matters is the total the
     * second phase then gets: a tally of zero must become {@link ProgressSink#UNKNOWN} and not 0, because a bar
     * whose denominator is zero is a bar that is instantly complete, which is the exact failure the HTTP
     * checkout's note refuses in the other direction.
     */
    @Test
    void in_process_the_encode_reports_nothing_and_the_model_bar_stays_indeterminate() throws Exception {
        EPackage library = libraryMetamodel();
        Project seed = gutenberg(library, BOOKS);
        Recording sink = new Recording();

        ServerConnection conn = InProcessServerConnection.of(
                new RepositoryService(new InMemoryPersistenceProvider()));
        try (EmfWorkspaceProject shared = EmfWorkspace.of(conn).reportingTo(sink)
                .share("library", seed, library, "initial import")) {
            assertEquals("library", shared.projectId(), "the share still produced the project");
        }

        assertEquals(List.of("Building the model"), sink.begun,
                "a binding that cannot see the encode must not announce a task it will never advance");
        assertEquals(ProgressSink.UNKNOWN, sink.totalFor("Building the model"),
                "and the model phase must be indeterminate rather than complete: a zero tally meaning a zero "
                        + "denominator is a full bar over work that has not started");
    }

    @Test
    void a_share_nobody_is_watching_still_works() throws Exception {
        // ProgressSink.NONE is the default, so an unreported share is the ordinary case rather than a
        // configuration -- and the layers between the workspace and the wire must carry no null for it.
        EPackage library = libraryMetamodel();
        Project seed = gutenberg(library, BOOKS);

        try (ServerLauncher.Node node = ServerLauncher.launch(plainHttp())) {
            try (EmfWorkspaceProject shared = EmfWorkspace.of(overHttp(node))
                    .share("library", seed, library, "initial import")) {
                assertFalse(shared.resource().getContents().isEmpty(),
                        "an unreported share still produced a resource with the library in it");
            }
        }
    }

    /**
     * A sink that throws from every method must not turn a completed share into a failed one — the rule
     * {@code ProgressSink.guarded} states, asserted on this path because the path is new. The share applies
     * {@code guarded} where it accepts the sink, so a producer never has to wrap its own reporting.
     */
    @Test
    void a_hostile_sink_cannot_fail_the_share() throws Exception {
        EPackage library = libraryMetamodel();
        Project seed = gutenberg(library, BOOKS);
        ProgressSink hostile = new ProgressSink() {
            @Override
            public void begin(String task, int total) {
                throw new IllegalStateException("disposed widget");
            }

            @Override
            public void worked(int units) {
                throw new IllegalStateException("disposed widget");
            }

            @Override
            public void done() {
                throw new IllegalStateException("disposed widget");
            }
        };

        try (ServerLauncher.Node node = ServerLauncher.launch(plainHttp())) {
            try (EmfWorkspaceProject shared = EmfWorkspace.of(overHttp(node)).reportingTo(hostile)
                    .share("library", seed, library, "initial import")) {
                assertTrue(shared.baseVersion() != null,
                        "the share completed and returned its root version despite a sink that throws from "
                                + "every method");
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    /** What the sink was told, task by task — the same recorder the checkout test uses. */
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

    /** A plaintext node: the encode under test is client-side, so nothing here needs TLS or a durable store. */
    private static ServerLauncher.Config plainHttp() {
        return new ServerLauncher.Config(0, 0, -1, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(), null, null, 5, 4,
                null, null, null, null, null, null, 10, null);
    }

    /** {@code java.net.URI} spelled out: this file imports EMF's {@code URI} for the resource names. */
    private static ServerConnection overHttp(ServerLauncher.Node node) {
        RepositoryHttpClient client = new RepositoryHttpClient(
                java.net.URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
        client.login("admin", "admin");
        return ServerConnection.http(client);
    }

    private Project gutenberg(EPackage library, int books) {
        ResourceSet resourceSet = mapper.newResourceSet(library);
        XMIResource generated = GutenbergModel.generate(library, resourceSet,
                URI.createURI("gutenberg.xmi"), books);
        return mapper.toProject(generated);
    }

    private EPackage libraryMetamodel() throws Exception {
        ResourceSet metaSet = mapper.newResourceSet();
        URI ecoreUri = URI.createFileURI(Path.of(getClass().getResource("/models/library.ecore").toURI())
                .toAbsolutePath().toString());
        return mapper.loadMetamodel(metaSet, ecoreUri).get(0);
    }
}
