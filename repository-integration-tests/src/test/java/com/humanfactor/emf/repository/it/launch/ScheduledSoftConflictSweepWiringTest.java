package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>{@code vellum.soft-conflicts.interval} is what starts the model-integrity sweep, which nothing asserted.</b>
 *
 * <h2>The gap, and the test that looks like it closes it</h2>
 *
 * {@code SoftConflictSweepTest} has four tests over {@code ServerLauncher.sweepSoftConflicts} — the violation
 * count, the gauge's pre-first-pass sentinel, a second pass replacing rather than accumulating, and a project
 * that throws without stopping the sweep. <b>All four call the static method directly</b>, so every one of them
 * is green on a node that schedules nothing. {@code TheServerChecksModelIntegrityTest} covers the layer below
 * that: what the launcher's builder installs in the {@link com.humanfactor.emf.repository.server.SoftConflictService}
 * it hands around. Neither layer is the question here, and no test in the tree set the key: a grep for
 * {@code VELLUM_SOFT_CONFLICTS_INTERVAL} across every test source matched nothing.
 *
 * <p>So delete {@code if (ops.softConflicts().intervalMillis() > 0)} from the launcher and the whole
 * soft-conflict suite stays green while a fleet that configured a periodic integrity check has none. This is
 * the gap the retention sweep had, twenty lines up in the same method, found by the same question — and it was
 * named as this one's next lead in the ledger entry that closed that one.
 *
 * <h2>The observables, and why the metric carries most of the weight</h2>
 *
 * {@code PerformanceMetrics} was built for precisely this reading, and says so: {@code
 * vellum_soft_conflict_sweeps_total} <em>"flat means nothing is checking model integrity"</em>, and
 * {@code vellum_soft_conflict_violations} holds <b>-1 until a sweep completes</b> so that
 * <em>"no sweep has run"</em> and <em>"a sweep found nothing"</em> are different readings. That sentinel is what
 * makes a scrape sufficient: the gauge leaving -1 cannot be produced by a quiet node.
 *
 * <p>Read through {@code /metrics} rather than through the {@code PerformanceMetrics} object, because the
 * composition claim is that the launcher hands the sweeper <em>the metrics instance the port exports</em>. A
 * sweep that updates a second, unexported instance is the shape {@code SnapshotCacheWiringTest} found for four
 * keys at once. The audit assertion is the independent half: it names the constraint that was violated, which
 * is evidence the pass examined real heads rather than merely completing.
 *
 * <h2>Three nodes, because the interval is not the only thing that can be inert</h2>
 *
 * The launcher audits, at boot, which of two states a sweeping node is in — features declared, or
 * <em>"containment checks INERT"</em>. The third test below pins that second state as observable: a node that
 * sweeps on schedule, over a head that violates single-container, and finds nothing because the operator
 * declared no containment features. It is the one state in which every number here is healthy and nothing is
 * being looked for.
 */
class ScheduledSoftConflictSweepWiringTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");
    private static final ModelElementId A = ModelElementId.fromString("a");
    private static final ModelElementId B = ModelElementId.fromString("b");
    private static final ModelElementId CHILD = ModelElementId.fromString("child");

    @Test
    void aConfiguredIntervalSweepsHeadsWithNobodyAskingForACheck() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(config(Map.of(
                "VELLUM_SOFT_CONFLICTS_INTERVAL", "250ms",
                "VELLUM_SOFT_CONFLICTS_CONTAINMENT_FEATURES", "owns")))) {
            seedDoubleContainedChild(node, "two-parents");

            String metrics = awaitSweepStartedAfterSeeding(node, 30_000);
            assertNotNull(metrics,
                    "vellum.soft-conflicts.interval=250ms and 30s later vellum_soft_conflict_sweeps_total had "
                            + "not advanced twice. Flat is the metric's own documented reading for 'nothing is checking "
                            + "model integrity': either the launcher is not reading the key into "
                            + "Tuning.Operations.SoftConflicts, or it reads it and starts no sweeper. The four "
                            + "SoftConflictSweepTest tests stay green through this, because every one of them "
                            + "calls sweepSoftConflicts directly.\n" + scrape(node));

            assertEquals(1L, gauge(metrics, "vellum_soft_conflict_violations"),
                    "a sweep completed and reported " + gauge(metrics, "vellum_soft_conflict_violations")
                            + " violations over a head whose child has two containers. -1 is the pre-first-pass "
                            + "sentinel, so that value would mean the counter above moved without this gauge "
                            + "being written; 0 means the pass ran and looked for nothing, which is what an "
                            + "undeclared containment policy produces -- and 'owns' is declared here.\n"
                            + metrics);

            SessionId sid = operator(node);
            List<AuditEvent> trail = node.admin().recentAudit(sid, 200);
            assertTrue(trail.stream()
                            .filter(e -> "soft-conflict-found".equals(e.action()))
                            .anyMatch(e -> e.detail() != null && e.detail().contains("single-container")),
                    "the sweep counted a violation and audited no soft-conflict-found naming the constraint, so "
                            + "an operator reading the trail sees a clean fleet. Saw: " + actions(trail));
            assertTrue(trail.stream().anyMatch(e -> "soft-conflict-sweep-configured".equals(e.action())),
                    "a sweeping node recorded no soft-conflict-sweep-configured event at boot -- the one place "
                            + "it states whether its containment checks are inert. Saw: " + actions(trail));
        }
    }

    /** No interval ⇒ no sweep, which is what gives the test above its meaning (and is the documented default). */
    @Test
    void withNoIntervalConfiguredNothingChecksIntegrityOnItsOwn() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(config(Map.of(
                "VELLUM_SOFT_CONFLICTS_CONTAINMENT_FEATURES", "owns")))) {
            seedDoubleContainedChild(node, "unchecked");

            assertNull(awaitSweeps(node, 1, 3_000),
                    "a sweep completed on a node that configured no interval -- twelve times the interval the "
                            + "test above needs. The sweep is running unconditionally, so that test says nothing "
                            + "about the key.\n" + scrape(node));
            assertEquals(-1L, gauge(scrape(node), "vellum_soft_conflict_violations"),
                    "the violation gauge left its pre-first-pass sentinel on a node that never swept, which "
                            + "would make the gauge assertion above satisfiable without a sweep");
            assertFalse(node.admin().recentAudit(operator(node), 200).stream()
                            .anyMatch(e -> "soft-conflict-sweep-configured".equals(e.action())),
                    "a node with no interval announced a configured sweep at boot");
        }
    }

    /**
     * The sweep runs and finds nothing, because nobody declared which features are containment edges. The
     * server stores metamodels as opaque bytes and cannot derive it, so this state is reachable by
     * configuration alone — and from the metrics it is indistinguishable from a clean fleet.
     */
    @Test
    void aSweepWithNoContainmentFeaturesDeclaredLooksForNothing() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(config(Map.of(
                "VELLUM_SOFT_CONFLICTS_INTERVAL", "250ms")))) {
            seedDoubleContainedChild(node, "inert");

            String metrics = awaitSweepStartedAfterSeeding(node, 30_000);
            assertNotNull(metrics, "no sweep completed, so this says nothing about the policy:\n" + scrape(node));
            assertEquals(0L, gauge(metrics, "vellum_soft_conflict_violations"),
                    "an undeclared containment policy reported violations over the same head the declared one "
                            + "finds. Then the policy is coming from somewhere other than "
                            + "vellum.soft-conflicts.containment-features, and the first test's gauge assertion "
                            + "is not about the declaration it names.\n" + metrics);

            String detail = node.admin().recentAudit(operator(node), 200).stream()
                    .filter(e -> "soft-conflict-sweep-configured".equals(e.action()))
                    .map(AuditEvent::detail).findFirst().orElse("<no sweep-configured event>");
            assertTrue(detail.contains("INERT"),
                    "this node sweeps every 250ms and looks for no containment violation at all, and its boot "
                            + "record does not say so. Every exported number is then healthy -- sweeps rising, "
                            + "violations zero -- for a node that is not checking the two invariants spec §8.5 "
                            + "asks for. Detail: " + detail);
        }
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    private static ServerLauncher.Config config(Map<String, String> extra) {
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret",
                "VELLUM_OPERATORS", "admin"));
        env.putAll(extra);
        return ServerLauncher.Config.fromEnvironment(env);
    }

    private static SessionId operator(ServerLauncher.Node node) {
        return node.sessions().login(new Credentials("admin", "secret")).id();
    }

    /**
     * A head that violates {@code single-container}: two elements each own the same child, committed separately
     * so that neither commit is wrong on its own — which is the whole reason these are state constraints rather
     * than operation-pair rules (spec §8.5).
     */
    private static void seedDoubleContainedChild(ServerLauncher.Node node, String projectId) {
        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
        client.login("admin", "secret");
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(A, "Node"));
        project.addElement(ModelElement.create(B, "Node"));
        project.addElement(ModelElement.create(CHILD, "Node"));
        VersionId head = client.share(projectId, project, LOG);
        head = client.commit(projectId, Branch.DEFAULT, head,
                new ChangePackage(List.of(owns(A, CHILD)), LOG), LOG);
        client.commit(projectId, Branch.DEFAULT, head,
                new ChangePackage(List.of(owns(B, CHILD)), LOG), LOG);
    }

    private static MultiReferenceOperation owns(ModelElementId parent, ModelElementId child) {
        return new MultiReferenceOperation(parent, "owns", true, 0, List.of(child));
    }

    /**
     * The scrape taken once a sweep has completed that provably <b>began after the seeding finished</b>, or
     * {@code null} if none did. Call it with the seeding already done.
     *
     * <h2>Why two passes and not one, which is a race this test had</h2>
     *
     * Waiting for {@code vellum_soft_conflict_sweeps_total} to move off zero is the obvious version and it is
     * wrong: a pass already in flight when the second commit landed completes against the pre-seed head, finds
     * nothing, and leaves the counter at 1 with the gauge at 0 — and the gauge holds only the <em>last</em>
     * pass's figure, so the later, correct pass is simply not what the test read. <b>The first draft of this
     * class did that</b>, passed, and was then shown to be luck by an injection it should have reddened and
     * did not: hardcoding the containment policy to {@code owns} left all three tests green, which is
     * impossible if the gauge assertions are about the policy. The diagnosis was a sub-second run with
     * {@code sweeps=1}.
     *
     * <p>The counter's value at entry plus two is the fix, because pass <em>n+1</em> may have started before
     * this call and pass <em>n+2</em> cannot have. The body is returned rather than a boolean so the gauge
     * assertion reads the same scrape that saw the counter arrive, for the same replaced-every-pass reason.
     */
    private static String awaitSweepStartedAfterSeeding(ServerLauncher.Node node, long withinMillis)
            throws Exception {
        return awaitSweeps(node, gauge(scrape(node), "vellum_soft_conflict_sweeps_total") + 2, withinMillis);
    }

    /** The scrape taken once {@code n} sweeps have completed, or {@code null} if that never happened. */
    private static String awaitSweeps(ServerLauncher.Node node, long n, long withinMillis) throws Exception {
        long deadline = System.nanoTime() + withinMillis * 1_000_000L;
        do {
            String body = scrape(node);
            if (gauge(body, "vellum_soft_conflict_sweeps_total") >= n) {
                return body;
            }
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        return null;
    }

    /** The value of one unlabelled Prometheus series, or {@link Long#MIN_VALUE} if the scrape has no such line. */
    private static long gauge(String scrape, String name) {
        for (String line : scrape.split("\n")) {
            if (line.startsWith(name + " ")) {
                return (long) Double.parseDouble(line.substring(name.length() + 1).trim());
            }
        }
        return Long.MIN_VALUE;
    }

    /** The Prometheus scrape, which the repository port serves unauthenticated. */
    private static String scrape(ServerLauncher.Node node) throws Exception {
        HttpResponse<String> resp = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(
                        URI.create("http://localhost:" + node.repositoryPort() + "/metrics")).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, resp.statusCode(), "the /metrics scrape did not answer 200");
        return resp.body();
    }

    private static List<String> actions(List<AuditEvent> trail) {
        return trail.stream().map(AuditEvent::action).distinct().toList();
    }
}
