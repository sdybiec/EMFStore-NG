package com.humanfactor.emf.repository.it.build;

import com.humanfactor.emf.repository.buildscan.CallGraph;
import com.humanfactor.emf.repository.buildscan.ClassFile;
import com.humanfactor.emf.repository.buildscan.CompiledOutput;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Every {@code SessionListener} callback either leaves widgets alone or marshals onto a display before touching
 * one — derived from the compiled callbacks rather than read from their sources.
 *
 * <h2>The convention, and the commit that got it backwards</h2>
 * {@code WorkbenchContext} notifies session listeners <b>on whatever thread published</b>, and every job,
 * executor and shutdown hook in this workbench may publish. A listener that touches a widget must therefore
 * marshal itself. {@code SessionListenersRunOnThePublishersThreadTest} pins that contract and the hazard; this
 * one checks the twelve listeners actually honour it.
 *
 * <p>It exists because reading them did not work. A commit in this branch wrapped the orphan reclaim's publish
 * in an {@code asyncExec} on the belief that notifying from a worker would be Invalid thread access — the
 * opposite of the contract, documented one file away. The withdrawal then said <i>"all six registered
 * listeners marshal"</i>: there are <b>twelve</b>, of which three had been read and four inferred, and five had
 * never been looked at. All twelve do marshal. <b>The conclusion survived and the evidence did not cover what
 * it claimed</b>, which is the kind of thing a guard fixes and a careful re-reading does not.
 *
 * <h2>Why this is exact, and was not derivable a commit ago</h2>
 * Every listener is a method reference held in a field and registered from a different method, so pairing a
 * callback with its registration needs field dataflow {@link CallGraph} does not have. The coarse alternative —
 * every {@code Runnable} in a registering class — flags the body of every {@code asyncExec}, which is the
 * marshalling pattern itself.
 *
 * <p>Naming the seam removed the problem. A method reference compiles to an {@code invokedynamic} whose
 * bootstrap names both the functional interface and the implementation method, so a callback is found by asking
 * for the sites whose SAM is {@code SessionListener#onSessionChanged} and reading their target. No dataflow, and
 * an {@code asyncExec} body is a plain {@code Runnable} that can never be mistaken for one.
 *
 * <h2>The two data files, and what each refusal means</h2>
 * The verdict is <b>empty</b>: no callback may reach a widget. Getting there needs two reviewed sets.
 *
 * <p>{@link #MARSHALS_FILE} holds the methods past which a callback's widget work is somebody else's thread —
 * SWT's own {@code asyncExec}/{@code syncExec}/{@code timerExec}, and <em>our</em> helpers that wrap them. A
 * helper has to be declared because {@link CallGraph} credits a lambda to its creator: a callback handing a
 * lambda to its own {@code runOnUi} reads as doing that work itself, one frame from the {@code asyncExec} that
 * makes it safe. Declaring one means reading it, which is the review this guard is for.
 *
 * <p>{@link #THREAD_SAFE_SWT} holds the SWT methods callable from any thread, which are SWT's documented
 * contract rather than this project's opinion: {@code isDisposed}, {@code getDisplay}, {@code getThread},
 * {@code getDefault}, {@code getCurrent}, {@code wake} and the three exec methods. Without them every
 * marshalling callback would be flagged by its own guard clause — {@code if (display == null ||
 * display.isDisposed()) return;} is how four of the twelve open.
 */
class SessionListenerCallbacksMarshalTest {

    /** The functional-interface method a session-listener method reference implements. */
    private static final String SAM = "com/vellum/workbench/ui/session/SessionListener#onSessionChanged";

    /** Owners whose methods touch widgets: SWT itself, and JFace, whose viewers and dialogs are widget-bound. */
    private static final List<String> UI_OWNERS = List.of("org/eclipse/swt/", "org/eclipse/jface/");

    /**
     * SWT methods callable from any thread — SWT's contract, not a judgement. {@code Widget.isDisposed} and
     * {@code Widget.getDisplay} carry no {@code checkWidget()}; the exec methods exist to be called from
     * elsewhere; {@code Display.getThread}/{@code getDefault}/{@code getCurrent}/{@code wake} are the documented
     * cross-thread surface. Matched by method name, because the owner a call records is the declared receiver
     * type — {@code label.isDisposed()} records {@code Label}, not {@code Widget} — and the owner is already
     * required to be SWT's by {@link #UI_OWNERS}.
     */
    private static final Set<String> THREAD_SAFE_SWT = Set.of(
            "isDisposed", "getDisplay", "getThread", "getDefault", "getCurrent", "wake",
            "asyncExec", "syncExec", "timerExec");

    /**
     * JFace accessors that hand back a widget without operating on one, kept apart from {@link #THREAD_SAFE_SWT}
     * because the claim is <b>weaker</b> and should not borrow that one's authority. SWT documents its
     * cross-thread surface; JFace documents no such thing for {@code Viewer.getControl()}, which is a field read
     * with no {@code checkWidget()} behind it.
     *
     * <p>It is here because {@code viewer.getControl().isDisposed()} is how four of the twelve listeners open
     * their guard clause, so without it they are all flagged for the act of checking whether they may proceed.
     * Note what it does not let through: anything the returned control is then <em>told to do</em> is an SWT
     * call on an SWT owner, and still seeds the graph.
     */
    private static final Set<String> WIDGET_ACCESSORS = Set.of("getControl", "getTable", "getTree", "getShell");

    private static final Path MARSHALS_FILE =
            Path.of("src", "test", "resources", "session-listener-marshals.txt");

    @Test
    void everySessionListenerCallbackMarshalsBeforeTouchingAWidget() throws IOException {
        List<Path> modules = declaredWorkbenchModules();
        assumeTrue(!modules.isEmpty(), "the workbench bundles are not compiled, so there are no callbacks to "
                + "ask this of. Run `mvn -DskipTests -Ptycho -f repository-rcp/pom.xml verify` first.");
        CompiledOutput.requireFresh(repoRoot(), modules, SerializableScan.REBUILD);

        CallGraph graph = graph(modules);
        Set<CallGraph.Ref> callbacks = callbacks(graph);
        assertFalse(callbacks.isEmpty(),
                "no invokedynamic site implements " + SAM + ", so this guard found nothing to check and would "
                        + "pass forever. Either the seam stopped being a named interface — it was a raw Runnable "
                        + "until the commit that added this test, and a guard could not be derived then — or the "
                        + "registrations stopped being method references.");

        Set<CallGraph.Ref> reachingUi = graph.reaching(this::touchesAWidget);
        List<String> unmarshalled = callbacks.stream().filter(reachingUi::contains)
                .map(callback -> callback + "\n      " + String.join("\n      -> ",
                        graph.pathTo(callback, this::touchesAWidget).stream().map(String::valueOf).toList()))
                .sorted().toList();

        assertEquals(List.of(), unmarshalled,
                "these session-listener callbacks can reach a widget WITHOUT marshalling. A listener is notified "
                        + "on whatever thread published — a job, an executor, a shutdown hook — so this is "
                        + "Invalid thread access waiting for a publish from the wrong thread.\n\n"
                        + "Either marshal the callback (display.asyncExec), or, if the path shown runs through one "
                        + "of our own helpers that already marshals, declare that helper in "
                        + MARSHALS_FILE.getFileName() + " — having read it.\n\n"
                        + String.join("\n  ", unmarshalled));
    }

    /** The declared marshalling helpers all exist, so a renamed one empties the cut instead of silently widening it. */
    @Test
    void everyDeclaredMarshallingHelperIsStillCalledBySomething() throws IOException {
        List<Path> modules = declaredWorkbenchModules();
        assumeTrue(!modules.isEmpty(), "the workbench bundles are not compiled.");
        CompiledOutput.requireFresh(repoRoot(), modules, SerializableScan.REBUILD);
        CallGraph graph = graph(modules);

        List<String> unused = ours(marshals()).stream()
                .filter(declared -> graph.callsMatching(
                        call -> declared.equals(call.owner() + "#" + call.name())).isEmpty())
                .sorted().toList();
        assertEquals(List.of(), unused,
                "these marshalling helpers are declared in " + MARSHALS_FILE.getFileName() + " and nothing in "
                        + "this project calls them, so each widens the cut for code that has gone. Asserting they "
                        + "are CALLED rather than merely present is the stronger form: a helper nobody calls is "
                        + "as good as renamed, and either way the declaration cannot be checked by reading it.\n"
                        + "A removed line is safe — it leaves the callback followed again, which is loud:\n  "
                        + String.join("\n  ", unused));
    }

    // ---------------------------------------------------------------------------------------------------------

    private CallGraph graph(List<Path> modules) throws IOException {
        return CallGraph.over(compiledOutputOf(modules), List.of("com/vellum/", "com/humanfactor/"),
                Set.of(), new TreeSet<>(marshals()), true);
    }

    /** Every implementation method behind an {@code invokedynamic} whose SAM is the session-listener method. */
    private static Set<CallGraph.Ref> callbacks(CallGraph graph) {
        Set<CallGraph.Ref> found = new TreeSet<>();
        for (CallGraph.Site site : graph.callsMatching(call -> SAM.equals(call.sam()))) {
            ClassFile.Call call = site.call();
            found.add(new CallGraph.Ref(call.owner(), call.name(), call.descriptor()));
        }
        return found;
    }

    /**
     * A call that needs the display thread: an SWT or JFace owner, minus the methods SWT documents as callable
     * from anywhere.
     *
     * <p>The null check is not defensive padding. A {@code Call}'s owner is null for a dynamic site whose
     * bootstrap names no implementation method — string concatenation is the common one, and this tree has
     * plenty — and the first run of this guard died on exactly that. The sibling predicate here never noticed
     * because it compares a constant with {@code equals}, which is null-safe by accident rather than by care.
     */
    private boolean touchesAWidget(ClassFile.Call call) {
        return call.owner() != null
                && UI_OWNERS.stream().anyMatch(prefix -> call.owner().startsWith(prefix))
                && !THREAD_SAFE_SWT.contains(call.name())
                && !WIDGET_ACCESSORS.contains(call.name());
    }

    private static List<String> marshals() throws IOException {
        Path file = Path.of("").toAbsolutePath().getFileName().toString().equals("repository-integration-tests")
                ? MARSHALS_FILE : Path.of("repository-integration-tests").resolve(MARSHALS_FILE);
        return Files.readAllLines(file, StandardCharsets.UTF_8).stream().map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();
    }

    /** The declared helpers that are ours — SWT's own exec methods are not this project's to still call. */
    private static List<String> ours(List<String> declared) {
        return declared.stream().filter(line -> line.startsWith("com/vellum/")).toList();
    }

    private static List<Path> declaredWorkbenchModules() throws IOException {
        Path rcp = repoRoot().resolve("repository-rcp");
        if (!Files.isDirectory(rcp)) {
            return List.of();
        }
        List<Path> out = new ArrayList<>();
        try (var children = Files.list(rcp)) {
            for (Path module : children.sorted().toList()) {
                // Not the test bundles. Their listeners are tests, and one of them is a DELIBERATE violation:
                // SessionListenersRunOnThePublishersThreadTest registers a listener that touches a widget from a
                // worker to prove SWT refuses it. Scanning that bundle would make this guard fail on its sibling's
                // negative case, which is the sibling working.
                String name = module.getFileName().toString();
                if (!name.endsWith(".tests") && Files.isDirectory(module.resolve("target").resolve("classes"))) {
                    out.add(module);
                }
            }
        }
        return out;
    }

    private static List<Path> compiledOutputOf(List<Path> modules) {
        return modules.stream().map(m -> m.resolve("target").resolve("classes")).filter(Files::isDirectory).toList();
    }

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        return here.getFileName().toString().equals("repository-integration-tests") ? here.getParent() : here;
    }
}
