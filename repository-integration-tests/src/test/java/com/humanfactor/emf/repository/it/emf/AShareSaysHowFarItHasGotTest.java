package com.humanfactor.emf.repository.it.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.client.progress.OperationAbandoned;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import com.humanfactor.emf.repository.client.progress.SafePoint;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspaceProject;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.h2.jdbcx.JdbcDataSource;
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

    private static int dbSeq;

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
     * <b>In process both phases report too, and the encode states a real total — which the HTTP one cannot.</b>
     *
     * <p>The same operation reports better here, for a reason that is about the format rather than the
     * transport: {@code BinaryVersionCodec.writeProject} must count the elements before it writes any, because
     * the count goes in the header, so {@code expecting} costs nothing. {@code WireCodec.encodeProject} has no
     * header and {@code Project} has no {@code size()}, so over HTTP the only honest answer is indeterminate.
     *
     * <p><b>The exact element count is also the control on the sizing pass.</b> A JDBC insert runs the writer
     * twice — once through {@code VersionCodec.sizeOf} to size the buffer, once to fill it — and that default
     * silences the counter for the first. Without the suppression this task would report {@code 2 x ELEMENTS}
     * against a denominator of {@code ELEMENTS}, so the equality below is what stands between the seam and a
     * bar that reaches 200%.
     *
     * <p>H2 rather than the in-memory provider, for the mirror of the reason the checkout test gives: the
     * in-memory provider keeps the {@code Version} object it was handed, so nothing is ever encoded and the
     * loop under test never runs.
     */
    @Test
    void in_process_both_phases_report_and_the_encode_states_a_real_total() throws Exception {
        EPackage library = libraryMetamodel();
        Project seed = gutenberg(library, BOOKS);
        Recording sink = new Recording();

        try (EmfWorkspaceProject shared = EmfWorkspace.of(inProcessOverH2()).reportingTo(sink)
                .share("library", seed, library, "initial import")) {
            assertEquals("library", shared.projectId(), "the reported share produced the project");
        }

        assertEquals(List.of("Publishing the project", "Building the model"), sink.begun,
                "two tasks here as well: the binary encode behind the store and then the EMF materialisation");
        assertEquals(ELEMENTS, sink.totalFor("Publishing the project"),
                "and this encode CAN state its denominator, because the blob header demands the count anyway");
        assertEquals(ELEMENTS, sink.workedUnderTask("Publishing the project"),
                "counted to exactly the element count -- not twice it. An insert runs this writer twice, for "
                        + "sizeOf and then for the write, and VersionCodec.sizeOf silences the counter for the "
                        + "first; without that this reads 2 x ELEMENTS against a total of ELEMENTS");
        assertEquals(ELEMENTS, sink.totalFor("Building the model"),
                "and the model phase takes the same number across");
    }

    /**
     * <b>The control that makes the indeterminate fallback non-vacuous.</b>
     *
     * <p>Both shipped bindings now report, so the fallback needs a binding that does not: this one leaves
     * {@code ServerConnection}'s four-argument default in place, which is what any third binding — or a test
     * double — gets for free. The counter is then never called, {@code ProgressSink.counting} never begins a
     * task, and what matters is the total the second phase gets. A tally of zero must become
     * {@link ProgressSink#UNKNOWN} and not 0, because a bar whose denominator is zero is instantly complete.
     */
    @Test
    void a_binding_that_cannot_report_leaves_the_model_bar_indeterminate() throws Exception {
        EPackage library = libraryMetamodel();
        Project seed = gutenberg(library, BOOKS);
        Recording sink = new Recording();
        ServerConnection silent = cannotReport(inProcessOverH2());

        try (EmfWorkspaceProject shared = EmfWorkspace.of(silent).reportingTo(sink)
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

    /**
     * <b>A stop asked for before the project is sent abandons it, and nothing reaches the server.</b>
     *
     * <p>The consequence sentence {@code SafePoint.BEFORE_THE_PROJECT_IS_SENT} shows the user is *"nothing was
     * sent and no project was created"*, and that is the half a user has to believe — so it is asserted against
     * the server rather than inferred from the throw. The project list is read over a second client, because
     * asking the abandoned one would be asking the thing under test.
     *
     * <p>The press is honoured at the end of the encode, not during it, which the safe point states and this
     * does not pretend otherwise: the cancellation here is requested from the start.
     */
    @Test
    void a_stop_before_the_request_abandons_the_share_and_creates_nothing() throws Exception {
        EPackage library = libraryMetamodel();
        Project seed = gutenberg(library, BOOKS);

        try (ServerLauncher.Node node = ServerLauncher.launch(plainHttp())) {
            OperationAbandoned abandoned = assertThrows(OperationAbandoned.class,
                    () -> EmfWorkspace.of(overHttp(node)).stoppableBy(() -> true)
                            .share("library", seed, library, "initial import"),
                    "a share with a stop already requested must abandon rather than publish");
            assertEquals(SafePoint.BEFORE_THE_PROJECT_IS_SENT, abandoned.safePoint(),
                    "and it must name the point it stopped at, since that is what carries the sentence the "
                            + "user is shown");

            RepositoryHttpClient onlooker = new RepositoryHttpClient(
                    java.net.URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
            onlooker.login("admin", "admin");
            assertFalse(onlooker.listProjects().contains("library"),
                    "the safe point promises the user that nothing was sent and no project was created. If the "
                            + "project exists, that promise is a lie and a stop the user cannot trust is worse "
                            + "than no stop at all");
        }
    }

    /**
     * The in-process binding offers no stop, and that is the default rather than a stub: there the encode is the
     * write behind the store, so the instant the safe point names has passed by the time the call returns.
     * Asserted so the asymmetry is a decision on record and not something a reader has to infer from silence.
     */
    @Test
    void in_process_a_requested_stop_does_not_abandon_the_share() throws Exception {
        EPackage library = libraryMetamodel();
        Project seed = gutenberg(library, BOOKS);

        try (EmfWorkspaceProject shared = EmfWorkspace.of(inProcessOverH2()).stoppableBy(() -> true)
                .share("library", seed, library, "initial import")) {
            assertEquals("library", shared.projectId(),
                    "the in-process share completes despite a requested stop, because it has no point at which "
                            + "abandoning would leave nothing behind");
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

    /**
     * In process over H2, so the share really encodes a blob.
     *
     * <p>The mirror of the checkout test's note: the in-memory provider keeps the {@code Version} object it is
     * handed, so there is no blob and nothing to count, and a test built on it would have recorded only
     * "Building the model" — correct for a store that never encodes anything and silent about the wait this
     * seam exists to report.
     */
    private static ServerConnection inProcessOverH2() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:shareprogress" + dbSeq++ + ";DB_CLOSE_DELAY=-1");
        return InProcessServerConnection.of(new RepositoryService(new JdbcPersistenceProvider(ds)));
    }

    /**
     * {@code delegate} with the counting overload <b>not</b> overridden — a binding that cannot report.
     *
     * <p>Written as a delegating wrapper rather than a hand-built stub so that the only difference from a real
     * connection is the one under test. Every method forwards; the four-argument {@code share} is simply left
     * to {@code ServerConnection}'s default, which is what a third binding gets for free.
     */
    private static ServerConnection cannotReport(ServerConnection delegate) {
        return new ServerConnection() {
            @Override
            public com.humanfactor.emf.repository.api.RepositoryEndpoint endpoint() {
                return delegate.endpoint();
            }

            @Override
            public com.humanfactor.emf.repository.api.CheckoutResult checkout(String projectId) {
                return delegate.checkout(projectId);
            }

            @Override
            public com.humanfactor.emf.repository.version.VersionId share(
                    String projectId, Project initial, com.humanfactor.emf.repository.change.LogMessage log) {
                return delegate.share(projectId, initial, log);
            }
        };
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
