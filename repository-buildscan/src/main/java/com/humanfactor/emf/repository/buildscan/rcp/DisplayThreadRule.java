package com.humanfactor.emf.repository.buildscan.rcp;

import com.humanfactor.emf.repository.buildscan.CallGraph;
import com.humanfactor.emf.repository.buildscan.ClassFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * <b>No code reachable from a display-thread entry point may reach a blocking transport call.</b> The rule the
 * Vellum Workbench runs against itself, with every project-specific input as a parameter so that an Eclipse RCP
 * application built on {@code com.vellum.rcp.ui} can run the same rule against its own bundles.
 *
 * <h2>Why this is worth adopting rather than rewriting</h2>
 * A freeze is invisible until a user complains. The rule itself is one sentence, and every hard part is in
 * deciding which methods are <em>on</em> the display thread — which is not a package, not an annotation and not
 * a naming convention. It is: a method is off the thread if something handed it to a utility that forks, and a
 * lambda belongs to the method that created it unless that method gave it away. Attributing lambdas to their
 * creator is {@link CallGraph}'s work and it is the reason this exists as code instead of as advice.
 *
 * <h2>What you supply</h2>
 * All of it is in {@link Config}, and none of it is Vellum's:
 * <ul>
 *   <li><b>roots</b> — your compiled output directories. Vellum's own jars do <em>not</em> need to be among
 *       them, which is the point of the next item.</li>
 *   <li><b>blockingOwner / blockingCall</b> — the call a thread waits on. This project uses
 *       {@code java/net/http/HttpClient#send}, a JDK class that is never in the scanned roots: the graph
 *       terminates on a <em>reference</em> in your bytecode, so naming a Vellum API method here works exactly
 *       the same way and needs no jar reading. An adopter whose own code never opens a socket should name the
 *       Vellum operations they must not call on the display thread.</li>
 *   <li><b>ourNames</b> — the package prefixes whose callees the graph follows. Keep it to code you compile;
 *       following a framework is how a call graph stops terminating.</li>
 *   <li><b>displaySide</b> — the prefixes that are user-interface code. An entry point outside these is not
 *       this rule's business, which is what stops a server tier's blocking call reading as a freeze.</li>
 *   <li><b>backgrounding</b> — the cut: the methods that run what they are handed on another thread. Build it
 *       with {@link #publicStaticsOf}, which reads them off the classes rather than listing them, so an
 *       overload added to a utility is covered by existing.</li>
 *   <li><b>detached</b> — {@code owner#name} of any <em>other</em> method that runs its argument elsewhere.
 *       Everything not named here is assumed to run it on the calling thread, which is the safe default and is
 *       why the set is small. Each entry is a claim about a framework method's contract, so it is worth a
 *       checked-in file with a reason per line rather than a literal.</li>
 * </ul>
 *
 * <h2>What this class deliberately does not do</h2>
 * <b>It does not assert.</b> Nothing in this library does — see the module's POM. {@link #verdict} returns the
 * two differences against your acknowledged list and {@link #chains} renders the actionable half; the
 * assertion, its message and its tolerance for a known exception are yours. That split is also what lets this
 * project keep nine assertions of its own, two of which name its own classes, outside the shipped artifact.
 *
 * <p><b>And it answers about compiled output, not about source.</b> Stale classes give a confident wrong answer,
 * so pair it with
 * {@link com.humanfactor.emf.repository.buildscan.CompiledOutput#requireFresh} before you believe a clean run.
 */
public final class DisplayThreadRule {

    /**
     * Everything the rule needs that is not Vellum's. See the class javadoc for what each field means and why
     * the defaults are not provided — a default here would be a guess about somebody else's application.
     *
     * @param linkingStores whether a callback stored by a constructor is joined to the methods that invoke its
     *                      seam. True is the answer you want; false builds the weaker graph, which is only
     *                      useful for measuring what the rule is worth
     */
    public record Config(List<Path> roots, List<String> ourNames, List<String> displaySide,
                         Set<CallGraph.Ref> backgrounding, Set<String> detached,
                         String blockingOwner, String blockingCall, boolean linkingStores) {
    }

    /** The two differences between what the scan finds and what a project has written down. */
    public record Verdict(Set<String> appeared, Set<String> gone, List<String> current) {

        /** Whether the acknowledged list and the scan agree exactly — the only state worth passing a build. */
        public boolean agrees() {
            return appeared.isEmpty() && gone.isEmpty();
        }
    }

    private final Config config;
    private final CallGraph graph;

    private DisplayThreadRule(Config config, CallGraph graph) {
        this.config = config;
        this.graph = graph;
    }

    /** Reads {@code config.roots()} and resolves the graph the rule is asked of. */
    public static DisplayThreadRule over(Config config) throws IOException {
        return new DisplayThreadRule(config, CallGraph.over(config.roots(), config.ourNames(),
                config.backgrounding(), config.detached(), config.linkingStores()));
    }

    /**
     * Every public static method of each named class, as {@link Config#backgrounding} wants them.
     *
     * <p>Read off the classes rather than written down, so an overload added to a utility is covered by
     * existing — and a <em>renamed</em> utility empties the set instead of silently keeping an entry, which is
     * a failure the caller's own floor assertion should notice.
     *
     * @param owners internal names, as the constant pool spells them: {@code com/vellum/rcp/ui/BackgroundWork}
     */
    public static Set<CallGraph.Ref> publicStaticsOf(List<Path> roots, List<String> owners) throws IOException {
        Set<CallGraph.Ref> cut = new TreeSet<>();
        for (Path root : roots) {
            for (String owner : owners) {
                Path file = root.resolve(owner + ".class");
                if (!Files.exists(file)) {
                    continue;
                }
                ClassFile utility = ClassFile.read(file);
                for (ClassFile.Method method : utility.methods) {
                    if (method.isPublicStatic() && !method.isLambdaBody()) {
                        cut.add(new CallGraph.Ref(utility.name, method.name(), method.descriptor()));
                    }
                }
            }
        }
        return cut;
    }

    /** The resolved graph, for the preconditions and the project-specific questions worth asking of it. */
    public CallGraph graph() {
        return graph;
    }

    /** Whether {@code call} is the blocking primitive this rule was configured with. */
    public boolean isBlockingPrimitive(ClassFile.Call call) {
        return config.blockingOwner().equals(call.owner()) && config.blockingCall().equals(call.name());
    }

    /**
     * The display-side methods that can reach the blocking call and are <b>not</b> reached from another one —
     * the places a freeze starts, rather than every method on the way down.
     *
     * <p>Lambda bodies are excluded, and not because they are safe: one handed to a backgrounding utility is
     * detached, so nothing calls it and it would read as an entry point; one handed to anything else is not
     * detached, so its creator is already on the list and the lambda would duplicate it. Either way the method
     * that decided is the one worth naming.
     */
    public Set<CallGraph.Ref> entryPoints() {
        Set<CallGraph.Ref> reaching = graph.reaching(this::isBlockingPrimitive);
        Set<CallGraph.Ref> displaySide = new TreeSet<>(reaching.stream()
                .filter(m -> isDisplaySide(m.owner())).toList());
        Set<CallGraph.Ref> entryPoints = new TreeSet<>();
        for (CallGraph.Ref method : displaySide) {
            if (!graph.isLambdaBody(method) && !graph.calledFromAny(method, displaySide)) {
                entryPoints.add(method);
            }
        }
        return entryPoints;
    }

    /** {@link #entryPoints} as the sorted lines a checked-in acknowledgement file holds. */
    public List<String> inventory() {
        return entryPoints().stream().map(CallGraph.Ref::toString).toList();
    }

    /**
     * What appeared and what went, against {@code acknowledged}.
     *
     * <p>Both directions, because they fail for opposite reasons and only one of them is a defect. An entry
     * that <b>appeared</b> is a freeze somebody added. An entry that is <b>gone</b> is a fix, and asserting it
     * is what stops the file accumulating lines about code that no longer exists — this project has had a
     * declaration go stale exactly that way, and it was the thing that caught a coverage hole.
     */
    public Verdict verdict(List<String> acknowledged) {
        List<String> current = inventory();
        Set<String> appeared = new TreeSet<>(current);
        appeared.removeAll(acknowledged);
        Set<String> gone = new TreeSet<>(acknowledged);
        gone.removeAll(current);
        return new Verdict(appeared, gone, current);
    }

    /**
     * The call chain from each named entry point down to the blocking call, which is the actionable half of a
     * failure: the list of names is <em>what</em>, and this is <em>how</em>.
     */
    public String chains(Set<String> named) {
        StringBuilder text = new StringBuilder();
        for (CallGraph.Ref entry : entryPoints()) {
            if (!named.contains(entry.toString())) {
                continue;
            }
            text.append("  ").append(graph.pathTo(entry, this::isBlockingPrimitive).stream()
                    .map(DisplayThreadRule::shortly).toList()).append('\n');
        }
        return text.toString();
    }

    private boolean isDisplaySide(String owner) {
        return config.displaySide().stream().anyMatch(owner::startsWith);
    }

    private static String shortly(CallGraph.Ref method) {
        return method.owner().substring(method.owner().lastIndexOf('/') + 1) + "." + method.name();
    }
}
