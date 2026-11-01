package com.humanfactor.emf.repository.it.build;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Which workbench entry points can still reach the network from the SWT display thread, counted rather than
 * guessed — and the list may only get shorter.
 *
 * <h2>What this closes</h2>
 * {@code TransportCallsLeaveTheDisplayThreadTest} asks the same question of source text and can only see a call
 * made directly <em>on</em> the transport client. Its own note says the larger half is invisible to it: a handler
 * that hands the client to a kit primitive, or that goes through a kit seam holding one, reaches the same socket
 * with nothing on the line to say so. The freeze that prompted that guard —
 * {@code OpenAttachmentHandler} → {@code BlobService.open} → {@code BlobTransport.getBlob} → the wire — is of
 * exactly that shape, so the cheap guard could not catch the defect whose absence created it.
 *
 * <p>{@link CallGraph} closes it by reading compiled output instead of source, which is the only way the chain is
 * visible at all: four modules, an interface dispatch, and a receiver whose type is nowhere on the calling line.
 *
 * <h2>Why this is a ledger with a ceiling rather than a clean assertion</h2>
 * The honest answer to the question is <b>not zero</b>, and pretending otherwise would have meant either a red
 * build or a guard narrowed until it agreed with the code. The first run found <b>every</b> handler that talks to
 * a server doing it inline, plus the history, permissions and repositories views refreshing themselves on the
 * display thread, plus the merge wizard's finish — a workbench-wide property, not a bug in one handler, and each
 * one a separate decision about which rounds get a modal dialog and which views need a job instead.
 *
 * <p>So the inventory is checked in beside this test and asserted <b>equal</b> to what the graph finds. Equality
 * rather than containment, in both directions and deliberately: a new entry is a freeze nobody meant to add, and
 * a missing entry is a fix that has to be recorded in the same commit that earns it. The file is data — it holds
 * no judgement about any entry, and this test prints its exact replacement when it disagrees.
 *
 * <p>It is a list, and this project distrusts lists. The distinction worth holding on to is <em>what</em> is
 * listed: nothing here defines the subject. What blocks, which calls reach it, which methods are entry points and
 * what counts as moving work off the thread are all derived — from one primitive, the class hierarchy, and the
 * public surface of one utility. The list is of acknowledged defects, and a list of those shrinks by being worked
 * through rather than drifting by being forgotten.
 *
 * <h2>Where it runs</h2>
 * The workbench is Tycho-only, so its compiled output does not exist in the ordinary reactor and this check
 * probes for it rather than inferring. Absent, it skips; the {@code rcp-resolve} workflow — which owns the
 * bundles and already installs the SDK jars — runs it where the output exists.
 */
class DisplayThreadTransportCallsTest {

    /**
     * The one call in this repository on which a thread waits for a server.
     *
     * <p>Not an assumption: {@code java.net.http.HttpClient.send} is the blocking form of the only HTTP client
     * the project uses, and both transports funnel into it — the JSON client through its own request helpers, and
     * the Hessian one through {@code JavaNetHessianConnectionFactory}. The seed assertion below is what would
     * notice if that stopped being true.
     */
    private static final String BLOCKING_OWNER = "java/net/http/HttpClient";
    private static final String BLOCKING_CALL = "send";

    /** The utility whose whole purpose is to run work off this thread; its public surface is the cut. */
    private static final String UTILITY = "com/vellum/workbench/ui/actions/BackgroundWork";

    /** The code this project compiles, as the constant pool spells it. */
    private static final List<String> OURS = List.of("com/humanfactor/emf/", "com/vellum/");

    /**
     * SWT, which runs what it is handed on the display thread rather than off it.
     *
     * <p>This names the thread the whole check is about, from the other side: {@link #UTILITY} is what leaves the
     * display thread and this is what <em>is</em> it. SWT is single-threaded by design — {@code Display}'s
     * {@code asyncExec}, {@code syncExec} and {@code timerExec} run their argument on the UI thread by
     * definition, and a widget listener is invoked on the thread that created the widget — so a lambda handed to
     * it has not been handed away in any sense this check cares about, and rule 3's "code we do not compile"
     * clause must not detach it. One type prefix, no method list, and nothing about it can drift.
     *
     * <p><b>JFace is deliberately not here, and the reason is not timidity.</b> It is genuinely mixed:
     * {@code ProgressMonitorDialog.run(true, …)} forks, which is the mechanism {@link #UTILITY} is built on, so
     * exempting {@code org/eclipse/jface/} would credit backgrounded work to the method that backgrounded it —
     * the exact error the constructor clause was added to undo. What a JFace listener can still hide is not left
     * to prose either; {@link #theOnlyThingsHidingWorkFromThisScanAreOnesThisProjectHasConsidered} counts it.
     */
    private static final List<String> SAME_THREAD = List.of("org/eclipse/swt/");

    /** The consumers that may detach a transport-reaching lambda, as data rather than as a paragraph. */
    private static final String HIDDEN = "display-thread-scan-blind-spots.txt";

    /** The workbench, which is the half that runs on the display thread. */
    private static final String WORKBENCH = "com/vellum/workbench/";

    /** The acknowledged inventory, beside this test because it is this test's data and nobody else's. */
    private static final String INVENTORY = "display-thread-transport-calls.txt";

    /**
     * Floors, all far below what the scan really finds.
     *
     * <p>Each guards a zero, not a number: a walk that read nothing, a graph with no edges, a primitive that
     * matched nothing. A floor near the real figure would be a hand-maintained count, and this branch has had
     * four of those drift.
     */
    private static final int FEWEST_PLAUSIBLE_CLASS_FILES = 500;
    private static final int FEWEST_PLAUSIBLE_METHODS = 2_000;

    @Test
    void everyWorkbenchEntryPointThatCanReachTheNetworkIsOneThisProjectHasAcknowledged() throws IOException {
        CallGraph graph = graph(true);
        Set<CallGraph.Ref> found = displayThreadEntryPoints(graph);

        List<String> acknowledged = lines(inventoryFile());
        List<String> current = found.stream().map(CallGraph.Ref::toString).toList();

        Set<String> appeared = new TreeSet<>(current);
        appeared.removeAll(acknowledged);
        Set<String> gone = new TreeSet<>(acknowledged);
        gone.removeAll(current);

        assertEquals(Set.of(), appeared,
                "these workbench entry points can reach the network from the display thread and are not in "
                        + INVENTORY + ". Each one freezes the workbench for the length of a server round trip: "
                        + "move the call off the thread (BackgroundWork, or a job where a modal dialog would be "
                        + "wrong), and if that is not this commit's business, say so by adding the line.\n\n"
                        + chains(graph, found, appeared)
                        + "\nPaste this as the whole file:\n\n" + String.join("\n", current) + "\n");
        assertEquals(Set.of(), gone,
                "these entries of " + INVENTORY + " no longer reach the network from the display thread, which "
                        + "is the direction this list is supposed to move — record it by removing them, in the "
                        + "commit that earned it. Paste this as the whole file:\n\n"
                        + String.join("\n", current) + "\n");
    }

    /**
     * The graph's own preconditions, because every number above is zero when one of them fails.
     *
     * <p>Four separate silences. A walk that found no class files reports an empty inventory. A graph with no
     * edges reports the same. A primitive that matches nothing makes every method clean. And a reference to one
     * of our own classes whose module was not built is a hole in the closure — the dangerous one, because the
     * walk succeeds and the answer is merely smaller: the merge wizard's path runs through the Hessian transport,
     * so a reactor built without it would have reported that wizard as fine.
     */
    @Test
    void theGraphIsCompleteEnoughForTheQuestionToMeanAnything() throws IOException {
        CallGraph graph = graph(true);
        List<Path> declared = declaredJavaModules();
        List<String> uncompiled = declared.stream()
                .filter(m -> !Files.isDirectory(m.resolve("target").resolve("classes")))
                .map(m -> repoRoot().relativize(m).toString()).sorted().toList();
        assertEquals(List.of(), uncompiled,
                "these modules declare Java and have not been compiled, so their classes are absent from the "
                        + "graph — and absence is invisible here rather than loud: an implementation missing from "
                        + "the hierarchy is an edge that is never drawn, so the inventory comes out SHORTER and "
                        + "says nothing. Run `mvn -B -ntp install -DskipTests` and, for the workbench bundles, "
                        + "`mvn -DskipTests -Ptycho -f repository-rcp/pom.xml verify`:\n  "
                        + String.join("\n  ", uncompiled));
        assertTrue(graph.classFilesRead() >= FEWEST_PLAUSIBLE_CLASS_FILES,
                "read only " + graph.classFilesRead() + " class files, under the floor of "
                        + FEWEST_PLAUSIBLE_CLASS_FILES + ". The compiled output is missing or the roots are "
                        + "wrong, and an empty walk reports every entry point as clean.");
        assertTrue(graph.methodCount() >= FEWEST_PLAUSIBLE_METHODS,
                "parsed only " + graph.methodCount() + " methods, under the floor of "
                        + FEWEST_PLAUSIBLE_METHODS + "; the method table is no longer being read.");
        assertFalse(graph.seeds(this::isBlockingPrimitive).isEmpty(),
                "no method in this project calls " + BLOCKING_OWNER + "." + BLOCKING_CALL + ", so nothing blocks "
                        + "and every entry point is clean. Either the transport stopped waiting on the JDK client "
                        + "or the primitive moved — in which case move it here.");
        assertEquals(Set.of(), graph.unresolved(),
                "the graph names classes of ours that no supplied root holds, so its closure is incomplete and "
                        + "its answer is smaller than the truth. Build the modules that own them:\n  "
                        + String.join("\n  ", graph.unresolved()));
    }

    /**
     * The cut earns its complexity, checked by removing it.
     *
     * <p>Rule 3 of {@link CallGraph} detaches a lambda handed to {@link #UTILITY} from the method that created
     * it, which is the whole difference between "dispatched the work" and "did the work". If that stopped
     * happening — a renamed utility, a reshaped call, an adjacency rule that no longer finds the lambda — the
     * inventory would quietly grow to include every method that correctly backgrounds its round trip, and the
     * acknowledged file would be edited to match. So the graph is built both ways and the uncut one has to be
     * strictly larger. Nothing is named: the assertion is that the cut changes the answer.
     */
    @Test
    void takingTheBackgroundingAwayPutsMoreEntryPointsOnTheList() throws IOException {
        Set<CallGraph.Ref> cut = displayThreadEntryPoints(graph(true));
        Set<CallGraph.Ref> uncut = displayThreadEntryPoints(graph(false));
        assertTrue(uncut.size() > cut.size(),
                "the inventory is the same size (" + cut.size() + ") whether or not work handed to "
                        + UTILITY + " is credited to the thread it runs on. So either nothing in the workbench "
                        + "backgrounds a round trip any more, or the cut has stopped finding the lambdas it is "
                        + "meant to detach — and in the second case every correctly-backgrounded call is about "
                        + "to be acknowledged as a defect.");
        assertTrue(uncut.containsAll(cut),
                "removing the cut dropped entry points instead of only adding them, which no reading of it "
                        + "allows: detaching fewer edges cannot make a method reach less.");
    }

    /**
     * The things that can hide a round trip from this scan, counted instead of described.
     *
     * <p>Rule 3 detaches a functional value its creator handed away, and every detachment is work this graph
     * stops accounting for. The previous entry wrote that down as prose — <em>"a lambda handed to an executor or
     * a job is invisible"</em> — and prose is not answerable: it names no instance, it cannot tell whether the
     * blind spot grew, and the one concrete example it gave ({@code Display.asyncExec}) turned out to be
     * something the scan should never have been blind to at all, which is why SWT is now exempt.
     *
     * <p>So the <b>consumers</b> that detach a lambda which reaches the network are a checked-in set. Each one is
     * a thing that takes work away where this scan loses it, and each is its own question: a worker thread or a
     * job is a correct hand-off and belongs here forever; a UI callback is a freeze and belongs in the inventory
     * instead. A new entry means someone has routed a round trip through a scheduler this project has not
     * thought about, and that is exactly the news worth having — it is the shape the next
     * {@code OpenAttachmentHandler} would hide behind now that the direct one is caught.
     *
     * <p>Equality in both directions, like the inventory: a consumer that stops hiding anything comes out of the
     * file. This asserts nothing about whether any entry is <em>right</em> to hide its work — only that nothing
     * hides work unexamined.
     */
    @Test
    void theOnlyThingsHidingWorkFromThisScanAreOnesThisProjectHasConsidered() throws IOException {
        CallGraph graph = graph(true);
        Set<CallGraph.Ref> reaching = graph.reaching(this::isBlockingPrimitive);
        Set<String> hiding = new TreeSet<>();
        for (CallGraph.Detachment detachment : graph.detachments()) {
            if (reaching.contains(detachment.target()) && detachment.creator().owner().startsWith(WORKBENCH)) {
                hiding.add(detachment.consumer().owner() + "#" + detachment.consumer().name());
            }
        }

        List<String> considered = lines(repoRoot().resolve("repository-integration-tests").resolve("src")
                .resolve("test").resolve("resources").resolve(HIDDEN));
        Set<String> appeared = new TreeSet<>(hiding);
        appeared.removeAll(considered);
        Set<String> gone = new TreeSet<>(considered);
        gone.removeAll(hiding);

        assertEquals(Set.of(), appeared,
                "these take a workbench lambda that reaches the network, and this scan stops following it there "
                        + "— so a round trip now runs somewhere it is not counted. Decide which it is: a worker "
                        + "thread or a job is a correct hand-off and the line belongs in " + HIDDEN + "; a UI "
                        + "callback runs on the display thread and belongs in " + SAME_THREAD + " instead, which "
                        + "puts the work back on the method that wrote it.\n\nPaste this as the whole file:\n\n"
                        + String.join("\n", hiding) + "\n");
        assertEquals(Set.of(), gone,
                "these no longer hide any workbench round trip, so the blind spot has shrunk — record it by "
                        + "removing them.\n\nPaste this as the whole file:\n\n" + String.join("\n", hiding) + "\n");
        assertFalse(hiding.isEmpty(),
                "nothing in the workbench hands a transport-reaching lambda to anything, which would mean rule 3 "
                        + "detaches nothing and this check is asserting over an empty set. More likely the "
                        + "detachments are no longer recorded.");
    }

    // ---------------------------------------------------------------------------------------------------------

    /**
     * Workbench methods that reach the blocking primitive and that nothing in the workbench calls.
     *
     * <p>The second half is what turns a path into an entry point. Every method along the way reaches the wire —
     * {@code HistoryBrowserView.applyRows} as much as the handler that led to it — and listing all of them would
     * make the inventory a transcript of the call graph instead of a list of places the workbench freezes.
     *
     * <p>Lambda bodies are excluded here and not because they are safe. One handed to the utility is detached, so
     * nothing calls it and it would read as an entry point; one handed to anything else is <em>not</em> detached,
     * so its creator is on the list and the lambda itself would be a duplicate of it. Either way the method that
     * decided is the one worth naming.
     */
    private Set<CallGraph.Ref> displayThreadEntryPoints(CallGraph graph) {
        Set<CallGraph.Ref> reaching = graph.reaching(this::isBlockingPrimitive);
        Set<CallGraph.Ref> workbench = new TreeSet<>(reaching.stream()
                .filter(m -> m.owner().startsWith(WORKBENCH)).toList());
        Set<CallGraph.Ref> entryPoints = new TreeSet<>();
        for (CallGraph.Ref method : workbench) {
            if (!graph.isLambdaBody(method) && !graph.calledFromAny(method, workbench)) {
                entryPoints.add(method);
            }
        }
        return entryPoints;
    }

    /** The call chain from each named entry point through to the socket, which is the actionable half. */
    private String chains(CallGraph graph, Set<CallGraph.Ref> found, Set<String> named) {
        StringBuilder text = new StringBuilder();
        for (CallGraph.Ref entry : found) {
            if (!named.contains(entry.toString())) {
                continue;
            }
            List<CallGraph.Ref> chain = graph.pathTo(entry, this::isBlockingPrimitive);
            text.append("  ").append(chain.stream().map(DisplayThreadTransportCallsTest::shortly).toList())
                    .append('\n');
        }
        return text.toString();
    }

    private static String shortly(CallGraph.Ref method) {
        String owner = method.owner().substring(method.owner().lastIndexOf('/') + 1);
        return owner + "." + method.name();
    }

    private boolean isBlockingPrimitive(ClassFile.Call call) {
        return BLOCKING_OWNER.equals(call.owner()) && BLOCKING_CALL.equals(call.name());
    }

    private CallGraph graph(boolean credited) throws IOException {
        List<Path> roots = compiledOutputOf(declaredJavaModules());
        assumeTrue(roots.stream().anyMatch(r -> r.toString().contains("com.vellum.workbench.ui")),
                "the workbench bundles are not compiled (" + Path.of("repository-rcp").toAbsolutePath()
                        + "/com.vellum.workbench.*/target/classes is absent), so there is nothing to ask this of. "
                        + "The workbench is Tycho-only and does not build in the default reactor: run "
                        + "`mvn -DskipTests -Ptycho -f repository-rcp/pom.xml verify` first, which is what the "
                        + "rcp-resolve workflow does before this check.");
        return CallGraph.over(roots, OURS, credited ? cutMethods(roots) : Set.of(), SAME_THREAD);
    }

    /**
     * Every public static method of {@link #UTILITY} — the cut, read off the utility rather than written down.
     *
     * <p>A fifth overload added there is covered by existing; a renamed utility empties this set, and the test
     * above is what notices.
     */
    private Set<CallGraph.Ref> cutMethods(List<Path> roots) throws IOException {
        Set<CallGraph.Ref> cut = new TreeSet<>();
        for (Path root : roots) {
            Path file = root.resolve(UTILITY + ".class");
            if (!Files.exists(file)) {
                continue;
            }
            ClassFile utility = ClassFile.read(file);
            for (ClassFile.Method method : utility.methods) {
                boolean publicStatic = (method.access() & ClassFile.ACC_STATIC) != 0
                        && (method.access() & 0x0001) != 0;
                if (publicStatic && !method.isLambdaBody()) {
                    cut.add(new CallGraph.Ref(utility.name, method.name(), method.descriptor()));
                }
            }
        }
        return cut;
    }

    /**
     * Every module's compiled output, Tycho bundles included — minus the test bundles.
     *
     * <p>Test code is left out of the graph rather than merely out of the report. A test that implements one of
     * our interfaces is a CHA implementation like any other, so a fake transport in a test bundle would make
     * every caller of that seam reach whatever the fake does.
     */
    /**
     * The modules whose compiled output this graph needs — <em>declared</em>, not discovered.
     *
     * <p>Walking the filesystem for {@code target/classes} is the obvious version and it is wrong twice over,
     * which {@link SerializableScan}'s note already records for its own scan: {@code target/classes} outlives the
     * build that made it, so a profile-only module built once on this machine joins the graph for good. And
     * silence is the wrong default here in a way it is not there — a module absent from a <em>hierarchy</em> does
     * not make the answer visibly smaller, it makes an edge that is never drawn. The merge wizard's path runs
     * through the Hessian transport; with that module missing the wizard reads as clean and nothing says so.
     *
     * <p>So the modules come from the POMs, and {@link #theGraphIsCompleteEnoughForTheQuestionToMeanAnything}
     * fails on any that is declared with Java in it and has not been compiled. The two halves are read
     * differently and for a reason: the root build's modules exclude anything inside a {@code <profile>}, because
     * a profile-only module is not part of this build; {@code repository-rcp}'s are taken from inside its
     * profile, because <em>all</em> of them are there — the whole workbench is Tycho-only.
     */
    private static List<Path> declaredJavaModules() throws IOException {
        Path root = repoRoot();
        List<Path> modules = new ArrayList<>(SerializableScan.allDeclaredModules(root));
        modules.addAll(modulesOf(root.resolve("repository-rcp")));
        List<Path> wanted = new ArrayList<>();
        for (Path module : modules) {
            String name = module.getFileName().toString();
            if (!name.endsWith("-tests") && !name.endsWith(".tests") && hasJava(module)) {
                wanted.add(module);
            }
        }
        return wanted;
    }

    /** Every {@code <module>} the POM in {@code dir} names, wherever it sits — profiles included. */
    private static List<Path> modulesOf(Path dir) throws IOException {
        Path pom = dir.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) {
            return List.of();
        }
        List<Path> modules = new ArrayList<>();
        try {
            javax.xml.parsers.DocumentBuilderFactory factory =
                    javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            org.w3c.dom.NodeList named = factory.newDocumentBuilder().parse(pom.toFile())
                    .getElementsByTagName("module");
            for (int i = 0; i < named.getLength(); i++) {
                Path module = dir.resolve(named.item(i).getTextContent().strip()).normalize();
                if (Files.isDirectory(module)) {
                    modules.add(module);
                }
            }
        } catch (Exception unreadable) {
            throw new IOException("cannot read the modules of " + pom, unreadable);
        }
        return modules;
    }

    /**
     * Whether {@code module} compiles Java of its own into {@code target/classes}.
     *
     * <p>Three kinds of module answer no, and the third is why this is not simply "has a {@code .java} file
     * anywhere". A feature, a product and a target definition have no source at all. A Tycho bundle keeps its
     * source directly under {@code src}, so the check cannot look only under {@code src/main/java}. And
     * {@code vellum-sdk-emf-sample-editor} has nothing but a <em>test</em> — it exists to run the EMF editor
     * generator and assert on what comes out — so it builds a jar with no {@code target/classes} at all, and
     * counting its test source made the completeness check demand output that this build never produces.
     */
    private static boolean hasJava(Path module) throws IOException {
        Path sources = module.resolve("src");
        if (!Files.isDirectory(sources)) {
            return false;
        }
        try (Stream<Path> tree = Files.walk(sources)) {
            return tree.anyMatch(p -> p.getFileName().toString().endsWith(".java")
                    && !sources.resolve("test").equals(p.getParent())
                    && !p.startsWith(sources.resolve("test")));
        }
    }

    private static List<Path> compiledOutputOf(List<Path> modules) {
        return modules.stream().map(m -> m.resolve("target").resolve("classes"))
                .filter(Files::isDirectory).toList();
    }

    /** The content lines of a checked-in data file: comments and blanks are commentary, not entries. */
    private static List<String> lines(Path file) throws IOException {
        return Files.exists(file)
                ? Files.readAllLines(file, StandardCharsets.UTF_8).stream().map(String::strip)
                        .filter(line -> !line.isEmpty() && !line.startsWith("#")).toList()
                : List.of();
    }

    private static Path inventoryFile() {
        return repoRoot().resolve("repository-integration-tests").resolve("src").resolve("test")
                .resolve("resources").resolve(INVENTORY);
    }

    /**
     * The repository root, the way the rest of this package finds it.
     *
     * <p>The checks in {@code it/docs} walk up looking for {@code docs/design/README.md}, and copying that here
     * was a mistake {@code DocReadingTestsAreTaggedTest} caught within the hour: naming a {@code docs/} path is
     * what makes a test a document reader, and a document reader has to carry {@code @Tag("docs")} so the fast
     * documents-only pass runs it. This reads no document — it reads bytecode — so the needle has to go, not the
     * tag. {@link SerialVersionUidPinnedTest} beside it already resolves the root without one.
     */
    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        return here.getFileName().toString().equals("repository-integration-tests") ? here.getParent() : here;
    }
}
