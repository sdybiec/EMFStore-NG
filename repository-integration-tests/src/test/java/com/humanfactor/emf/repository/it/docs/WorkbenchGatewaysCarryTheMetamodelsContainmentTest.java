package com.humanfactor.emf.repository.it.docs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Every workbench sync action gets its gateway through {@code OpenedProject}, so every one of them carries the
 * project metamodel's containment policy.
 *
 * <h2>A source assertion, and why this one has to be</h2>
 * The RCP bundle builds only under the {@code tycho} profile and its tests drive a real workbench under
 * {@code xvfb-run}, so the reactor this test runs in cannot execute a handler at all. The SWTBot tier can, and does
 * — but it asserts that a Commit <em>succeeds</em>, not what its gateway was configured with. Deleting the
 * containment join from {@code OpenedProject} leaves all 93 of those tests green.
 *
 * <p>So the wiring is held here, by reading the sources: the same posture PROD-06's drain-wiring link is recorded
 * under, and for the same reason — no effect test can reach it. What this catches is the regression that actually
 * happens: someone adds a fourth sync action, writes {@code new ControllerSyncGateway(...)} the way the other three
 * used to, and gets a gateway that silently checks no containment. That is invisible in every other way, because a
 * missing soft warning looks exactly like a model with nothing wrong.
 *
 * <p>It is a weaker claim than an effect test and is written as one: it says the call is on the path, not that the
 * path works. That the path works is {@code RubricContainmentReachesTheInboxOverHttpTest}'s job, over HTTP, in a
 * module that can run it.
 */
class WorkbenchGatewaysCarryTheMetamodelsContainmentTest {

    private static final String HANDLERS = "repository-rcp/com.vellum.workbench.ui/src/com/vellum/workbench/ui/handlers";
    private static final String OPENED_PROJECT =
            "repository-rcp/com.vellum.workbench.ui/src/com/vellum/workbench/ui/actions/OpenedProject.java";

    /** The sync actions: each opens a project space and drives a {@code SyncGateway} over it. */
    private static final List<String> SYNC_HANDLERS = List.of(
            "CommitHandler.java", "SyncHandler.java", "UpdateHandler.java");

    @Test
    void theSharedOpenerInstallsTheMetamodelsContainmentPolicy() throws IOException {
        String source = read(repoRoot().resolve(OPENED_PROJECT));

        assertTrue(source.contains("WorkspaceActions.installContainment("),
                OPENED_PROJECT + " is where every workbench sync action gets its gateway. Without the "
                        + "installContainment call none of them checks containment, and nothing else in this "
                        + "repository would notice: a soft warning that is never emitted looks like a clean model.");
        assertTrue(source.contains("BackgroundWork.run("),
                "the resolution fetches the metamodel from the server, so it must stay off the display thread — "
                        + "which is the whole reason the three handlers share this opener rather than each calling "
                        + "installContainment where they used to build their gateway");
    }

    @Test
    void everySyncHandlerGoesThroughTheSharedOpener() throws IOException {
        for (String handler : SYNC_HANDLERS) {
            String source = read(repoRoot().resolve(HANDLERS).resolve(handler));
            assertTrue(source.contains("OpenedProject.open("),
                    handler + " must take its gateway from OpenedProject.open, or it runs without the project "
                            + "metamodel's containment policy while its siblings run with it");
        }
    }

    /**
     * No handler builds a gateway directly. This is the half that catches a <em>new</em> action rather than a
     * changed one — the three above are named, and a fourth written tomorrow is not.
     */
    @Test
    void noHandlerConstructsItsOwnSyncGateway() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(repoRoot().resolve(HANDLERS))) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".java")).toList()) {
                if (read(file).contains("new ControllerSyncGateway(")) {
                    offenders.add(file.getFileName().toString());
                }
            }
        }
        assertEquals(List.of(), offenders,
                "these handlers build their own gateway, so it carries no containment policy: " + offenders
                        + ". Take it from OpenedProject.open instead — which also keeps the metamodel fetch off "
                        + "the display thread, the trap that made this a shared opener rather than a third line "
                        + "copied into each handler.");
    }

    private static String read(Path file) throws IOException {
        assertTrue(Files.exists(file), file + " does not exist; this scan is asserting nothing");
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    private static Path repoRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → the repo root is three parents up.
            Path testClasses = Path.of(WorkbenchGatewaysCarryTheMetamodelsContainmentTest.class
                    .getProtectionDomain().getCodeSource().getLocation().toURI());
            return testClasses.getParent().getParent().getParent();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("cannot locate the test-classes directory", e);
        }
    }
}
