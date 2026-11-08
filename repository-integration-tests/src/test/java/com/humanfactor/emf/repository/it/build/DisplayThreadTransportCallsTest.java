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

    /**
     * The utilities whose whole purpose is to run work off this thread; their public surfaces are the cut.
     *
     * <p>Two of them, because a view and a handler want opposite things. {@code BackgroundWork} opens a modal
     * dialog, which is right for something the user asked for and wrong for a refresh triggered by a selection
     * landing somewhere. {@code ViewRefresh} runs an Eclipse job, supersedes an older read and drops a render
     * into a disposed widget. Both are named here and neither is listed method by method — the cut is whatever
     * public statics they declare, so an overload added to either is covered by existing.
     */
    private static final List<String> UTILITIES = List.of(
            "com/vellum/rcp/ui/BackgroundWork",
            "com/vellum/rcp/ui/ViewRefresh");

    /** The code this project compiles, as the constant pool spells it. */
    private static final List<String> OURS = List.of("com/humanfactor/emf/", "com/vellum/");

    /**
     * The declared consumers that run what they are handed on <em>another</em> thread. Everything else runs it
     * here.
     *
     * <p>This replaced a package prefix, and the reason is JFace. Exempting {@code org/eclipse/swt/} worked
     * because SWT is single-threaded by design, but the same move cannot be made for JFace: it is genuinely
     * mixed — {@code ProgressMonitorDialog.run(true, …)} forks, which is the mechanism {@link #UTILITIES} are built
     * on, while a content provider, a label provider and every {@code add…Listener} are invoked while painting,
     * on the display thread. A package prefix cannot tell those apart, and nor can the functional interface
     * alone, because {@code Runnable} is what both {@code Display.asyncExec} and {@code new Thread} take.
     *
     * <p>So the discriminator is the consumer, and the <b>default is the calling thread</b>. That is the whole
     * change: under the previous default a consumer nobody had thought about hid a round trip, and under this one
     * it reports one. Both are wrong answers when the list is incomplete, but the second is loud and the first is
     * silent, and the list that remains — things that run work elsewhere — is small and each entry has a contract
     * you can cite, where the list it replaces would be every callback API in the platform.
     */
    private static final String DETACHED = "detached-callbacks.txt";

    /** The workbench, which is the half that runs on the display thread. */
    /**
     * The display-side code this guard watches: the workbench's own bundles <b>and the reusable RCP kit</b>.
     *
     * <h2>Why this is two prefixes and not one</h2>
     * It was {@code "com/vellum/workbench/"} alone, which was the same thing until ADR 0020 moved
     * {@code BackgroundWork}, {@code ViewRefresh}, {@code MergeActions}, the merge wizard and the change tree
     * into {@code com.vellum.rcp.ui} so a third-party RCP host could adopt them. Every one of those runs on the
     * display thread, and after the move not one of them was inside this prefix — so the entry-point set below,
     * and the two reachable-from sets, had quietly stopped covering the code this whole file exists to watch. A
     * freeze introduced in {@code BackgroundWork} would not have appeared in {@link #INVENTORY}.
     *
     * <p>Caught by {@code detached-callbacks.txt}, not by anybody noticing: the declaration for
     * {@code IWizardContainer#run} became "about code that has gone", because its only caller
     * ({@code MergeWizard#performFinish}) had left the prefix. That is the acknowledgement file doing the job it
     * is for, one layer removed from the thing it was written about.
     */
    private static final List<String> DISPLAY_SIDE = List.of("com/vellum/workbench/", "com/vellum/rcp/");

    /** True when {@code owner} is display-side code — see {@link #DISPLAY_SIDE}. */
    private static boolean isDisplaySide(String owner) {
        return DISPLAY_SIDE.stream().anyMatch(owner::startsWith);
    }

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
     * <p>Rule 3 of {@link CallGraph} detaches a lambda handed to one of {@link #UTILITIES} from the method that created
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
                        + UTILITIES + " is credited to the thread it runs on. So either nothing in the workbench "
                        + "backgrounds a round trip any more, or the cut has stopped finding the lambdas it is "
                        + "meant to detach — and in the second case every correctly-backgrounded call is about "
                        + "to be acknowledged as a defect.");
        assertTrue(uncut.containsAll(cut),
                "removing the cut dropped entry points instead of only adding them, which no reading of it "
                        + "allows: detaching fewer edges cannot make a method reach less.");
    }

    /**
     * Every callback this graph stops following is one the project has written down.
     *
     * <p>Part of {@link #DETACHED} is an input to the graph, so for those lines the equality below is a
     * declaration rather than a discovery — which is the point, not a weakness. The <b>constructor</b> clause is
     * structural and declared nowhere, and that is what this still finds: a constructor that stores a
     * transport-reaching callback detaches it, and the entry has to be understood before it may be written down.
     * Both constructor lines in that file arrived this way, and the second of them arrived only once the scope
     * below was widened.
     *
     * <p>Where the real catch moved to is the inventory. Under the previous default an undeclared consumer
     * <em>hid</em> a round trip; now it reports one, on the method that dispatched it. So the news about a
     * scheduler nobody thought about arrives as a new inventory line that looks wrong, and the fix is to add it
     * here — loud either way, where before it was silent.
     *
     * <p>Equality in both directions, like the inventory: an entry that stops detaching anything comes out, so
     * the file cannot accumulate declarations about code that no longer exists. It asserts nothing about whether
     * an entry is <em>right</em> to run elsewhere — only that nothing is assumed to without being written down.
     */
    @Test
    void everyCallbackThisGraphStopsFollowingIsOneDeclaredToRunElsewhere() throws IOException {
        CallGraph graph = graph(true);
        Set<CallGraph.Ref> reaching = graph.reaching(this::isBlockingPrimitive);
        // Reachable FROM the workbench, not merely written in it. The detachment that keeps CommitHandler off
        // the inventory is SyncEngine's `drainExecutor.execute(this::drainOutbox)`, three modules away in the
        // kit — so scoping this to workbench-authored detachments would have declared the executors unused and
        // then demanded their removal, which is how a check ends up arguing with itself.
        Set<CallGraph.Ref> downstream = graph.reachableFrom(m -> isDisplaySide(m.owner()));
        Set<String> detaching = new TreeSet<>();
        for (CallGraph.Detachment detachment : graph.detachments()) {
            boolean mine = UTILITIES.contains(detachment.consumer().owner());
            if (!mine && reaching.contains(detachment.target()) && downstream.contains(detachment.creator())) {
                detaching.add(detachment.consumer().owner() + "#" + detachment.consumer().name());
            }
        }

        List<String> declared = lines(detachedFile());
        Set<String> appeared = new TreeSet<>(detaching);
        appeared.removeAll(declared);
        Set<String> gone = new TreeSet<>(declared);
        gone.removeAll(detaching);

        assertEquals(Set.of(), appeared,
                "these take a workbench callback that reaches the network, and this graph stops following it "
                        + "there without " + DETACHED + " saying it runs elsewhere. A constructor that stores "
                        + "the callback is the usual reason, and it is only safe when the stored method shows up "
                        + "as an entry point of its own — check that it is in the inventory under its own name "
                        + "before writing the line.\n\nPaste this as the whole file:\n\n"
                        + String.join("\n", detaching) + "\n");
        assertEquals(Set.of(), gone,
                "these are declared to run work elsewhere and no longer take any workbench callback that reaches "
                        + "the network, so the declaration is about code that has gone — remove them.\n\n"
                        + "Paste this as the whole file:\n\n" + String.join("\n", detaching) + "\n");
        assertFalse(detaching.isEmpty(),
                "nothing in the workbench hands a transport-reaching callback anywhere this graph stops "
                        + "following, which would mean rule 3 detaches nothing and this check asserts over an "
                        + "empty set. More likely the detachments are no longer recorded.");
    }

    /**
     * Rule 4 earns its keep, and retires nothing it did not link.
     *
     * <p>The rule joins a constructor-stored callback to the methods of the holding class that invoke its seam,
     * and the one entry it was written for is {@code HistoryBrowserView.operationsOf}: a change-set read that had
     * already been moved onto an Eclipse job, listed as a display-thread freeze for two commits because its only
     * caller was a field. So two things are checked, and the second is the one that matters.
     *
     * <p><b>It does something.</b> Built without the rule, the inventory is larger — if it ever stops being, then
     * either nothing stores a transport-reaching callback any more or the match has stopped finding them, and in
     * the second case entries are about to reappear with no explanation.
     *
     * <p><b>It only retires what it linked.</b> Every entry the rule removes has to be a callback the rule itself
     * joined to an invoker. That is the mechanism claim rather than the outcome: rule 4 also <em>adds</em> reach,
     * so it could in principle retire a method by giving some unrelated chain a new edge, and an inventory that
     * shrank for that reason would be a silently wrong answer of exactly the kind this file keeps warning about.
     * Nothing is named here — the retired set and the linked set are both derived, and the assertion is that one
     * is inside the other.
     */
    @Test
    void takingAwayTheStoreLinkPutsTheStoredCallbacksBackOnTheList() throws IOException {
        CallGraph linked = graph(true, true);
        Set<CallGraph.Ref> with = displayThreadEntryPoints(linked);
        Set<CallGraph.Ref> without = displayThreadEntryPoints(graph(true, false));
        Set<CallGraph.Ref> retired = new TreeSet<>(without);
        retired.removeAll(with);

        assertFalse(retired.isEmpty(),
                "the inventory is the same (" + with.size() + " entries) whether or not a callback stored by a "
                        + "constructor is credited to the method that invokes it. Either nothing in this project "
                        + "stores a transport-reaching callback any more, or rule 4's match has stopped finding "
                        + "them — and in the second case the entries it was retiring are about to reappear on "
                        + INVENTORY + " with nothing to say why.");

        Set<CallGraph.Ref> callbacks = new TreeSet<>(linked.storeLinks().stream()
                .map(CallGraph.StoreLink::callback).toList());
        Set<CallGraph.Ref> unexplained = new TreeSet<>(retired);
        unexplained.removeAll(callbacks);
        assertEquals(Set.of(), unexplained,
                "rule 4 took these off the inventory without having linked them to anything, so they were "
                        + "retired by some edge it added elsewhere rather than by the mechanism it claims — which "
                        + "is a smaller answer with no reason behind it:\n  "
                        + String.join("\n  ", unexplained.stream().map(CallGraph.Ref::toString).toList())
                        + "\n\nwhat it did link:\n  "
                        + String.join("\n  ", linked.storeLinks().stream().map(Object::toString).sorted()
                                .distinct().toList()));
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
                .filter(m -> isDisplaySide(m.owner())).toList());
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
        return graph(credited, true);
    }

    private CallGraph graph(boolean credited, boolean linkingStores) throws IOException {
        List<Path> modules = declaredJavaModules();
        List<Path> roots = compiledOutputOf(modules);
        assumeTrue(roots.stream().anyMatch(r -> r.toString().contains("com.vellum.workbench.ui")),
                "the workbench bundles are not compiled (" + Path.of("repository-rcp").toAbsolutePath()
                        + "/com.vellum.workbench.*/target/classes is absent), so there is nothing to ask this of. "
                        + "The workbench is Tycho-only and does not build in the default reactor: run "
                        + "`mvn -DskipTests -Ptycho -f repository-rcp/pom.xml verify` first, which is what the "
                        + "rcp-resolve workflow does before this check.");
        CompiledOutput.requireFresh(repoRoot(), modules);
        return CallGraph.over(roots, OURS, credited ? cutMethods(roots) : Set.of(),
                new TreeSet<>(lines(detachedFile())), linkingStores);
    }


    /**
     * Every public static method of every {@link #UTILITIES} entry — the cut, read off the classes rather than
     * written down.
     *
     * <p>An overload added to either is covered by existing; a renamed utility empties this set, and the test
     * above is what notices.
     */
    private Set<CallGraph.Ref> cutMethods(List<Path> roots) throws IOException {
        Set<CallGraph.Ref> cut = new TreeSet<>();
        for (Path root : roots) {
            for (String utilityName : UTILITIES) {
                Path file = root.resolve(utilityName + ".class");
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

    private static Path detachedFile() {
        return resource(DETACHED);
    }

    private static Path inventoryFile() {
        return resource(INVENTORY);
    }

    /**
     * {@code IWizardContainer#run} is declared detached on the strength of ONE CALL SITE passing
     * {@code fork=true}, so this asserts that it is still the only one of ours.
     *
     * <h2>Why this entry and not the others</h2>
     * {@code detached-callbacks.txt} calls {@code IProgressService#busyCursorWhile} its strongest entry
     * because the <em>type</em> guarantees the fork — "run the runnable in a non-UI Thread" — with no
     * parameter to get wrong. {@code IWizardContainer#run} is the opposite: {@code run(false, …)} runs the
     * operation on the <b>calling</b> thread, which in a wizard is the display thread. The declaration is
     * per-method, and {@code fork} is an argument this graph does not read, so the entry is only as safe as
     * the call sites behind it.
     *
     * <h2>The note said "the only caller" and there were two</h2>
     * That claim was false when this test was written: {@code EXTLibraryModelWizard}, in the vendored
     * {@code org.eclipse.emf.examples.library.editor} bundle, calls {@code getContainer().run(false, false,
     * operation)} — and that bundle IS among the scanned roots, because the scan takes every
     * {@code repository-rcp} module with Java in it. Nothing hid behind it, for a reason the note never gave:
     * the operation it forks is built from EMF classes, and this graph only follows callees under
     * {@code com/humanfactor/emf/} or {@code com/vellum/}. The safety was a <em>scope</em> property, not the
     * {@code fork=true} the note cited — which is the same failure as an inventory note explaining an entry by
     * a cause that had already been fixed.
     *
     * <p>So the claim worth holding is the narrow one: among OUR classes, that method has exactly one caller,
     * and it is the one whose {@code fork=true} was read by hand. A second caller is not a defect — it is a
     * place someone has to go and check the first argument, which is what this failure says.
     *
     * <h2>What it does not cover</h2>
     * A transport-reaching lambda of ours handed to somebody <em>else's</em> {@code run(false, …)} would still
     * be cut, and no caller of ours would appear. That needs the argument, and reading constant operands is
     * more than {@link ClassFile} does today. Named rather than built, because nothing in this tree does it.
     */
    @Test
    void theOnlyCallerOfTheWizardContainersForkingRunIsTheOneWhoseForkFlagWasRead() throws IOException {
        CallGraph graph = graph(true);
        Set<String> ourCallers = new TreeSet<>();
        for (CallGraph.Site site : graph.callsMatching(
                call -> "org/eclipse/jface/wizard/IWizardContainer".equals(call.owner())
                        && "run".equals(call.name()))) {
            if (site.in().owner().startsWith("com/vellum/")) {
                ourCallers.add(site.in().owner() + "#" + site.in().name());
            }
        }

        assertEquals(Set.of("com/vellum/rcp/ui/dialogs/MergeWizard#performFinish"), ourCallers,
                "detached-callbacks.txt declares IWizardContainer#run as running its callback elsewhere, and "
                        + "that is true only of run(fork=true, …) — run(false, …) runs it on the calling "
                        + "thread, which in a wizard is the display thread. The declaration is per-method and "
                        + "this graph does not read the fork argument, so a new caller has to be checked by "
                        + "hand: open it, confirm the first argument is true, and add it here. If it passes "
                        + "false and hands over a callback that reaches the network, the detachment is hiding "
                        + "a freeze and the right fix is at that call site.");
    }

    /**
     * The {@code Executor#execute} detachment is a claim about this project's WIRING, and this derives the half
     * of it that bytecode can see: nothing the workbench reaches creates a same-thread {@code Executor}.
     *
     * <h2>Why this entry needs it and the others do not</h2>
     * {@code detached-callbacks.txt} says it outright — <i>"an Executor MAY be synchronous. This line is a
     * statement about how this project wires them, not about the type, and it is the one entry here that a
     * change of wiring could falsify."</i> A {@code Job} runs on a worker and a {@code Thread} is a thread, but
     * {@code Executor} is an interface with a legal same-thread implementation, and this tree ships one:
     * {@code InMemoryNotificationTransport.direct()} is {@code Runnable::run}, public and documented as
     * <i>"dispatches on the calling thread"</i>. If such an executor were ever handed to a workbench-reachable
     * {@code execute} that takes a transport-reaching callback, the graph would cut the callback and the freeze
     * would vanish from the inventory — silently, which is the one failure direction this whole file is built
     * to avoid.
     *
     * <h2>What the audit found, so this test knows what it is protecting</h2>
     * Five workbench-reachable {@code execute} sites, and only one is injectable at all: {@code SyncEngine}'s
     * {@code drainExecutor}, whose single production constructor is {@code SyncEngineService} passing
     * {@code Executors.newSingleThreadExecutor}. The three {@code opener}s ({@code AutoUpdateManager},
     * {@code PresenceManager}, {@code SpeculationManager}) and the HTTP client's {@code reconnector} /
     * {@code sender} are all final fields initialised in place from {@code Executors}, so there is no wiring to
     * get wrong. {@code direct()} is reachable from no workbench class and is called only by two tests.
     *
     * <h2>How a same-thread executor is recognised</h2>
     * An {@code invokedynamic} whose SAM is {@code Executor#execute} records the functional interface in
     * {@link ClassFile.Call#sam()} and the IMPLEMENTATION method in its owner/name — so {@code Runnable::run}
     * as an {@code Executor} is exactly {@code sam = Executor#execute} with an implementation of
     * {@code Runnable#run}. That is the only same-thread spelling in this tree; a grep for the lambda forms
     * ({@code r -> r.run()} and friends) finds none, and those would need the lambda body read instead, which
     * is named here rather than built.
     */
    @Test
    void nothingTheWorkbenchReachesCreatesASameThreadExecutor() throws IOException {
        CallGraph graph = graph(true);
        Set<CallGraph.Ref> downstream = graph.reachableFrom(m -> isDisplaySide(m.owner()));
        List<CallGraph.Site> everywhere = graph.callsMatching(
                call -> "java/util/concurrent/Executor#execute".equals(call.sam())
                        && "java/lang/Runnable".equals(call.owner())
                        && "run".equals(call.name()));
        Set<String> sameThread = new TreeSet<>();
        Set<String> anywhere = new TreeSet<>();
        for (CallGraph.Site site : everywhere) {
            anywhere.add(site.in().owner() + "#" + site.in().name());
            if (downstream.contains(site.in())) {
                sameThread.add(site.in().owner() + "#" + site.in().name());
            }
        }

        // POSITIVE CONTROL, and the reason this test is not vacuous. The assertion below is that a set is
        // EMPTY, which a predicate matching nothing at all would also satisfy -- so first prove the predicate
        // still recognises the one same-thread Executor this tree is known to contain. If `direct()` is
        // renamed or rewritten, THIS fails and says so, instead of the real check passing for free.
        assertTrue(anywhere.contains("com/humanfactor/emf/repository/event/InMemoryNotificationTransport#direct"),
                "the Runnable::run recogniser found no same-thread Executor anywhere, not even "
                        + "InMemoryNotificationTransport#direct, which is one. So it has stopped matching -- "
                        + "an invokedynamic's SAM is read from its NameAndType and its owner/name are the "
                        + "implementation method, and one of those has moved. Until it matches again the "
                        + "assertion below is empty-vs-empty and proves nothing. Found: " + anywhere);

        assertEquals(Set.of(), sameThread,
                "these are reachable from the workbench and build an Executor that runs its command on the "
                        + "CALLING thread (Runnable::run). " + DETACHED + " detaches Executor#execute "
                        + "unconditionally, so a transport-reaching callback handed to one of these is cut out "
                        + "of the graph and its freeze disappears from " + INVENTORY + " without anything "
                        + "saying so. Either keep the same-thread executor away from the workbench's reach, or "
                        + "stop detaching Executor#execute and detach the specific wirings instead.");
    }

    /**
     * A declared consumer that is <b>our own method</b> only runs the callback elsewhere if it hands it onward,
     * so this asserts that it does.
     *
     * <h2>The remaining hand-maintained claim in that file</h2>
     * Seven of its nine entries are somebody else's code, safe by a type's contract or because a thread is a
     * thread. The two guarded already were the wiring-dependent ones. That leaves the entries that are
     * <em>ours</em> — where the declaration is a statement about a method in this tree, and an edit to that
     * method can falsify it with nothing looking. {@code UserManagementView#run} is the live one: its javadoc
     * says <i>"Runs one admin write off the display thread"</i>, and it is true only because the body forwards
     * to {@code BackgroundWork.run}. Rewrite it to call the admin API inline and the declaration starts cutting
     * four handlers' callbacks out of the graph, silently.
     *
     * <h2>The group is derived from the data, not from the comments</h2>
     * {@code detached-callbacks.txt} is one flat list; its two halves — IT RUNS ELSEWHERE and IT IS STORED —
     * live in prose. But the discriminator is in the data: every stored entry is a {@code <init>} (a
     * constructor cannot run anything later) and every runs-elsewhere entry is not. So "ours, and expected to
     * fork" is {@code com/vellum/} or {@code com/humanfactor/} and not a constructor, which needs no second
     * list to maintain.
     *
     * <p>Forwarding counts when the body calls a cut utility ({@link #UTILITIES}, whose statics are the derived
     * cut) or another declared consumer — the second because a chain of two of ours is still a fork, and
     * requiring {@code BackgroundWork} by name would forbid it for no reason.
     */
    @Test
    void everyDeclaredConsumerOfOursHandsTheCallbackOnward() throws IOException {
        CallGraph graph = graph(true);
        List<String> declared = lines(detachedFile());
        Set<String> mustFork = new TreeSet<>();
        for (String entry : declared) {
            boolean ours = entry.startsWith("com/vellum/") || entry.startsWith("com/humanfactor/");
            if (ours && !entry.endsWith("#<init>")) {
                mustFork.add(entry);
            }
        }

        Set<String> forwarding = new TreeSet<>();
        for (CallGraph.Site site : graph.callsMatching(call -> call.owner() != null
                && (UTILITIES.contains(call.owner())
                        || declared.contains(call.owner() + "#" + call.name())))) {
            forwarding.add(site.in().owner() + "#" + site.in().name());
        }

        Set<String> inlining = new TreeSet<>(mustFork);
        inlining.removeAll(forwarding);
        assertEquals(Set.of(), inlining,
                "these are declared in " + DETACHED + " as running a callback elsewhere, and they are OUR "
                        + "methods, and their bodies hand the callback to nothing that does. A declaration like "
                        + "that cuts every caller's callback out of the graph, so a freeze inside one stops "
                        + "appearing in " + INVENTORY + " with nothing to say so. Either forward to "
                        + "BackgroundWork / ViewRefresh (or another declared consumer), or remove the line and "
                        + "let the graph follow the callback where it actually runs.");
        assertFalse(mustFork.isEmpty(),
                "no entry in " + DETACHED + " is one of our own non-constructor methods, so this check is "
                        + "asserting over an empty set. Either every runs-elsewhere consumer is now somebody "
                        + "else's code — in which case this test is dead and should go — or the entries have "
                        + "stopped being spelled owner#name and the filter above no longer recognises them.");
    }

    /**
     * The conflict inbox is read in <b>one</b> place in the workbench, and {@code SyncHandler} is not it.
     *
     * <h2>Why a claim this narrow gets a guard</h2>
     * {@code SyncGateway#conflicts()} reads like an accessor and is a server round trip — the finding that put
     * two entries on {@link #INVENTORY}, because {@code ControllerSyncGateway.conflicts} calls
     * {@code previewUpdate()} for the incoming span before it can build the unified inbox. Both of those were
     * fixed by routing through {@code MergeActions.readConflicts}, which forks it.
     *
     * <p>Sync's conflict path is the third caller of the Merge Wizard and makes <b>no</b> trip at all:
     * {@code PushConflictException} carries the inbox the push aborted on, so the handler calls
     * {@code MergeActions.describe}. Re-reading there would be a <b>correctness</b> bug and not merely a wasted
     * trip — the head can move again between the refusal and the wizard, and the user would be shown conflicts
     * their push was not refused for, chosen sides and all.
     *
     * <p>Nothing else would catch that. The inventory guard would not: {@code readConflicts} forks, so swapping
     * {@code describe} for it introduces no display-thread call and the list stays at four. The UI tests would
     * not: the fixture's head does not move twice, so both spellings pass. It would look like a simplification
     * in review and read green everywhere.
     *
     * <h2>The first version of this test passed against its own injection</h2>
     * It asserted that {@code MergeActions} is the only {@code com/vellum/} class that calls
     * {@code SyncGateway#conflicts} — and then the injection that swapped {@code describe} for
     * {@code readConflicts} in {@code SyncHandler} <b>passed</b>. Of course it did: the handler never calls
     * {@code conflicts()} itself either way; {@code readConflicts} does, inside {@code MergeActions}, which is
     * where the call site already was. The claim was about <em>which helper the handler calls</em> and the scan
     * was looking one level too deep, so it measured something true and unrelated.
     *
     * <p>Reachability cannot separate them either, and that is worth stating so nobody tries it: {@code push}
     * reaches {@code conflicts()} through {@code RebasingPush} to populate the exception, so the real
     * {@code SyncHandler} reaches it too. <b>The only discriminator is the direct call</b>, which is what the
     * second assertion below pins. The first assertion is kept because it is a real invariant — the round trip
     * has one call site in the workbench — but it is no longer asked to carry this claim.
     *
     * <h2>What it does not cover</h2>
     * The kit's own callers ({@code RebasingPush} reading the inbox to populate the exception, and
     * {@code CommitViewModel} binding it) are the mechanism that makes the inbox travel, and they are supposed
     * to call it. Restricting to {@code com/vellum/} is what separates the two, and it means a second kit-side
     * reader would pass here — correctly, because the kit is not on a display thread.
     */
    @Test
    void theWorkbenchReadsTheConflictInboxInExactlyOnePlaceAndSyncIsNotIt() throws IOException {
        CallGraph graph = graph(true);
        String mergeActions = "com/vellum/rcp/ui/MergeActions";

        Set<String> ourReaders = new TreeSet<>();
        for (CallGraph.Site site : graph.callsMatching(
                call -> "com/humanfactor/emf/repository/clientkit/sync/SyncGateway".equals(call.owner())
                        && "conflicts".equals(call.name()))) {
            if (site.in().owner().startsWith("com/vellum/")) {
                ourReaders.add(site.in().owner());
            }
        }
        assertEquals(Set.of(mergeActions), ourReaders,
                "SyncGateway#conflicts() is a SERVER ROUND TRIP wearing an accessor's name, and the workbench "
                        + "reads it in one place — MergeActions.readConflicts, which forks it. A reader "
                        + "elsewhere on the display thread is a freeze, and " + INVENTORY + " will say so. The "
                        + "owner is compared without the method so a lambda's synthetic name cannot make this "
                        + "pass or fail by accident.");

        // The assertion that actually discriminates: WHICH helper each caller asks for. See the note above --
        // the first version of this test checked the line above only, and the injection sailed through it.
        Set<String> paying = ourCallersOf(graph, mergeActions, "readConflicts");
        Set<String> free = ourCallersOf(graph, mergeActions, "describe");

        assertEquals(Set.of("com/vellum/workbench/ui/handlers/UpdateHandler",
                        "com/vellum/workbench/ui/services/WorkbenchAutoUpdateReactions"), paying,
                "readConflicts makes a server round trip to build the inbox, and only a caller that has no "
                        + "inbox should ask for one. SyncHandler appearing here is the mistake this exists for: "
                        + "PushConflictException already carries the inbox the push aborted on, so a second read "
                        + "is worse than wasteful — the head can move again between the refusal and the wizard, "
                        + "and the user would be shown conflicts their push was not refused for, chosen sides "
                        + "and all. Call MergeActions.describe with the inbox you already hold.");
        assertTrue(free.contains("com/vellum/workbench/ui/handlers/SyncHandler"),
                "SyncHandler must reach the wizard through MergeActions.describe — the no-round-trip path over "
                        + "the inbox PushConflictException carried. It does not, which means either the conflict "
                        + "branch stopped opening the wizard (TheSyncConflictOpensTheMergeWizardTest is the test "
                        + "that says so in behaviour) or it is reading the inbox again by some other route. "
                        + "Callers found: " + free);
    }

    /** Our direct callers of one {@code owner#name}, by class, so a lambda's synthetic name cannot matter. */
    private static Set<String> ourCallersOf(CallGraph graph, String owner, String name) throws IOException {
        Set<String> callers = new TreeSet<>();
        for (CallGraph.Site site : graph.callsMatching(
                call -> owner.equals(call.owner()) && name.equals(call.name()))) {
            if (site.in().owner().startsWith("com/vellum/") && !site.in().owner().equals(owner)) {
                callers.add(site.in().owner());
            }
        }
        return callers;
    }

    private static Path resource(String name) {
        return repoRoot().resolve("repository-integration-tests").resolve("src").resolve("test")
                .resolve("resources").resolve(name);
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
