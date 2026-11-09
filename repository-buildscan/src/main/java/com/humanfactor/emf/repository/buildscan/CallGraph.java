package com.humanfactor.emf.repository.buildscan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * A method-level call graph over this project's own compiled output, built to answer one shape of question:
 * <b>which of our methods can reach a given primitive?</b>
 *
 * <h2>Why bytecode and not source</h2>
 * The question that needed this is whether a workbench handler reaches the network, and the chain runs
 * {@code OpenAttachmentHandler} → {@code BlobService.open} → {@code BlobTransport.getBlob} →
 * {@code RepositoryHttpClient.getBlob} → {@code HttpClient.send}: four modules, an interface dispatch, and a
 * receiver whose type is nowhere on the line that calls it. A source scan can see the first hop and nothing
 * after it, and a source scan that guessed at the rest would be a worse answer than none. Compiled output
 * carries the types, so the walk is arithmetic instead of inference.
 *
 * <h2>The three rules that make the answer usable</h2>
 * <ol>
 *   <li><b>Class-hierarchy analysis, but only over our own types.</b> A call on an interface we declare is
 *       resolved to every implementation we compile, because that is the seam the question is about — a
 *       {@code BlobTransport} really is an HTTP client at runtime. Interfaces we do <em>not</em> declare get no
 *       such treatment, and that is the load-bearing half: {@code Supplier.get} is a JDK interface, so
 *       {@code BackgroundWork.run} does not resolve to the lambdas handed to it, and a helper that runs other
 *       people's work does not inherit the reach of all of it.</li>
 *   <li><b>A lambda belongs to the method that created it.</b> {@code invokedynamic} is followed to the
 *       bootstrap's implementation method, so work inside a lambda counts against the method holding the lambda.
 *       Without this a handler could put a round trip in a closure, hand it to anything at all — including
 *       something that runs it right back on the calling thread — and read as clean.</li>
 *   <li><b>…unless the creator handed it somewhere that runs it on another thread.</b> Then the creator is
 *       credited with dispatching the work rather than doing it. Two cases say so: the consumer is a
 *       <b>constructor</b>, which stores what it is given rather than running it, or the consumer is named in
 *       {@code cutting} / {@code elsewhere}. <b>Everything else is assumed to run what it is given on the
 *       calling thread</b>, which is what most consumers of a functional value do — {@code Optional.map},
 *       {@code Stream.filter}, {@code Map.computeIfAbsent}, an SWT {@code asyncExec}, a JFace listener. The
 *       lambda is identified by adjacency — the {@code invokedynamic} immediately before the call that consumes
 *       it — which is why {@link ClassFile.Call}s stay in bytecode order.</li>
 *   <li><b>A callback a constructor stored is run where the storing class invokes that seam.</b> Rule 3's
 *       constructor clause says a store is not a call, which is true and leaves a question open — <em>then who
 *       runs it?</em> — and leaving it open is what made {@code HistoryBrowserView.operationsOf} read as an entry
 *       point for a round trip that had been moved onto an Eclipse job: its one caller is the field the content
 *       provider stored, so the graph held no edge to it at all, and a method with no callers is a root. This
 *       answers the question from the class that stored it: for every {@code invokedynamic} a constructor took,
 *       the site's {@link ClassFile.Call#sam() functional-interface method} is matched against the calls in the
 *       storing class's own bodies, and an edge is drawn from each one that invokes it. Rule 3 still holds —
 *       whoever <em>built</em> the object is not credited with the work — and the work now lands on whoever
 *       <em>runs</em> it, which for the provider is a lambda handed to {@code ViewRefresh}, where the cut takes
 *       it off the display thread honestly rather than by a name in a file.</li>
 * </ol>
 *
 * <h2>Why rule 4 is scoped to the storing class</h2>
 * The broad version — register every lambda as an implementation of the interface it was created for, and let CHA
 * resolve any call to that interface's method — is simpler, and it is the one shape of this that can take the
 * whole guard down with it. The cut works by detaching a lambda from its creator <em>while the creator still
 * calls the helper</em>, so the moment a helper's own parameter type resolves to the lambdas handed to it,
 * {@code BackgroundWork.run} reaches whatever any of them reach and every caller of it reads as frozen. Rule 1's
 * second half says exactly this about {@code Supplier.get} and it is the reason the helpers' work parameters are
 * JDK types; the broad rule would make that a property nobody had written down, waiting for the first overload
 * that takes a seam of ours.
 *
 * <p>Scoped to the class that did the storing, it cannot do that: a constructor-store is not a {@code cutting}
 * consumer, and no helper stores the work it is about to run. What the scope gives up is a field read from
 * <em>outside</em> the storing class — a provider handing its source to a second object, say — which stays
 * invisible, so this is an improvement on nothing rather than a closed hole. It is also CHA-imprecise in the
 * ordinary way: two fields of the same functional type in one class are not told apart, and both stored callbacks
 * are credited to every method that invokes either. That errs toward reporting a freeze, which is the direction
 * this file argues for everywhere else.
 *
 * <h2>Why that default, which was the other way round first</h2>
 * The clause began as "code we do not compile runs it we-know-not-where, so detach it", and that is wrong in the
 * one direction a guard cannot afford. It silently un-counted everything a toolkit calls back on the <em>same</em>
 * thread: an SWT {@code Display.asyncExec}, a widget listener, a JFace content provider. Two real freezes were
 * hiding behind exactly that — a diagnostics *Export Bundle* button whose scrape has a five-second connect
 * timeout and a five-second read timeout, in two different views.
 *
 * <p>Inverted, the failure direction inverts with it. A consumer that really does run work elsewhere and is not
 * declared makes the graph report work on the method that dispatched it — a freeze that is not one, which is
 * loud and gets a line added. Under the old default the same omission <em>hid</em> a freeze, which is silent.
 * **Over-reporting is recoverable and under-reporting is not**, so the list that remains is of things that run
 * elsewhere, not of things that run here; the first is small and each entry has a contract you can cite, while
 * the second is every callback API in the platform.</p>
 *
 * <h2>What it over- and under-approximates</h2>
 * Over: CHA resolves a call to every implementation, so a seam with several implementations reaches the union of
 * them, and one method of an overload set standing in for another is possible where descriptors coincide after
 * erasure. Under: reflection, a service loader and a thread handed a bare {@code Runnable} are all invisible,
 * and so is anything in a module whose output is absent — which is why {@link #unresolved()} exists and why
 * callers are expected to fail on it rather than report a smaller answer.
 */
public final class CallGraph {

    /** A method, as the constant pool spells it: internal class name, method name, descriptor. */
    public record Ref(String owner, String name, String descriptor) implements Comparable<Ref> {

        @Override
        public int compareTo(Ref other) {
            int byOwner = owner.compareTo(other.owner);
            int byName = byOwner != 0 ? byOwner : name.compareTo(other.name);
            return byName != 0 ? byName : descriptor.compareTo(other.descriptor);
        }

        @Override
        public String toString() {
            return owner + "#" + name + descriptor;
        }
    }

    private final Map<String, ClassFile> classes;
    private final Map<Ref, List<Ref>> forward;
    private final Map<Ref, Set<Ref>> backward;
    private final Map<Ref, List<ClassFile.Call>> bodies;
    private final Set<String> unresolved;
    private final int classesRead;
    private final List<Detachment> detached;
    private final List<StoreLink> storeLinks;

    private CallGraph(Map<String, ClassFile> classes, Map<Ref, List<Ref>> forward, Map<Ref, Set<Ref>> backward,
                      Map<Ref, List<ClassFile.Call>> bodies, Set<String> unresolved, int classesRead,
                      List<Detachment> detached, List<StoreLink> storeLinks) {
        this.classes = classes;
        this.forward = forward;
        this.backward = backward;
        this.bodies = bodies;
        this.unresolved = unresolved;
        this.classesRead = classesRead;
        this.detached = detached;
        this.storeLinks = storeLinks;
    }

    /** Every functional value rule 3 detached from its creator. */
    public List<Detachment> detachments() {
        return detached;
    }

    /** Every edge rule 4 drew: the stored callbacks, and where their holder runs each one. */
    public List<StoreLink> storeLinks() {
        return storeLinks;
    }

    /**
     * Reads every {@code .class} under {@code roots} and resolves the edges between them.
     *
     * @param roots    directories of compiled output
     * @param ourNames internal-name prefixes of the code this project compiles; only these get CHA, and only a
     *                 reference to one of these that is missing from {@code roots} counts as {@link #unresolved}
     * @param cutting  our own methods that run work on another thread; a lambda handed to one is detached from
     *                 its creator (see rule 3 above)
     * @param elsewhere {@code owner#name} of any other method that runs what it is handed on another thread.
     *                 Everything not named here is assumed to run it on the <em>calling</em> thread
     * @param linkingStores whether rule 4 runs — false builds the graph that leaves a constructor-stored callback
     *                 with no caller at all, which is only useful for asking what that rule is worth
     */
    public static CallGraph over(List<Path> roots, List<String> ourNames, Set<Ref> cutting, Set<String> elsewhere,
                          boolean linkingStores) throws IOException {
        Map<String, ClassFile> classes = new TreeMap<>();
        int read = 0;
        for (Path root : roots) {
            try (Stream<Path> tree = Files.walk(root)) {
                for (Path file : tree.filter(p -> p.getFileName().toString().endsWith(".class")).toList()) {
                    read++;
                    ClassFile parsed = ClassFile.read(file);
                    if (parsed != null) {
                        classes.put(parsed.name, parsed);
                    }
                }
            }
        }

        Map<String, Set<String>> directSubtypes = new HashMap<>();
        for (ClassFile klass : classes.values()) {
            List<String> supertypes = new ArrayList<>(klass.interfaces);
            if (klass.superName != null) {
                supertypes.add(klass.superName);
            }
            for (String supertype : supertypes) {
                directSubtypes.computeIfAbsent(supertype, k -> new HashSet<>()).add(klass.name);
            }
        }

        Map<Ref, List<ClassFile.Call>> bodies = new TreeMap<>();
        for (ClassFile klass : classes.values()) {
            for (ClassFile.Method method : klass.methods) {
                bodies.put(new Ref(klass.name, method.name(), method.descriptor()), method.calls());
            }
        }

        Set<String> unresolved = new TreeSet<>();
        Map<Ref, List<Ref>> forward = new TreeMap<>();
        List<Detachment> detached = new ArrayList<>();
        Map<String, Map<String, Set<Ref>>> stored = new TreeMap<>();
        for (Map.Entry<Ref, List<ClassFile.Call>> entry : bodies.entrySet()) {
            List<ClassFile.Call> calls = entry.getValue();
            Map<Integer, ClassFile.Call> cut = cutIndices(calls, cutting, elsewhere);
            List<Ref> targets = new ArrayList<>();
            for (int i = 0; i < calls.size(); i++) {
                ClassFile.Call call = calls.get(i);
                if (call.owner() == null || !ours(call.owner(), ourNames)) {
                    continue;
                }
                if (cut.containsKey(i)) {
                    ClassFile.Call consumer = cut.get(i);
                    Ref target = new Ref(call.owner(), call.name(), call.descriptor());
                    detached.add(new Detachment(entry.getKey(), target,
                            new Ref(consumer.owner(), consumer.name(), consumer.descriptor())));
                    if ("<init>".equals(consumer.name()) && call.sam() != null) {
                        stored.computeIfAbsent(consumer.owner(), owner -> new TreeMap<>())
                                .computeIfAbsent(call.sam(), sam -> new TreeSet<>()).add(target);
                    }
                    continue;
                }
                if (!classes.containsKey(call.owner())) {
                    unresolved.add(call.owner());
                    continue;
                }
                targets.addAll(resolve(call, classes, directSubtypes, bodies));
            }
            forward.put(entry.getKey(), targets);
        }
        List<StoreLink> links = linkingStores ? linkStoredCallbacks(stored, bodies, forward) : List.of();

        Map<Ref, Set<Ref>> backward = new HashMap<>();
        forward.forEach((caller, callees) ->
                callees.forEach(callee -> backward.computeIfAbsent(callee, k -> new HashSet<>()).add(caller)));
        return new CallGraph(classes, forward, backward, bodies, unresolved, read, detached, links);
    }

    /**
     * One functional value that rule 3 detached: who created it, what it runs, and what took it away.
     *
     * <p>The {@code consumer} is the field that matters and the reason this is recorded rather than discarded.
     * Every detachment is work this graph stops accounting for, so the set of consumers is <b>the exact list of
     * things that can hide a round trip from this scan</b> — and a list computed from the tree is answerable,
     * where the prose version ("a lambda handed to a scheduler is invisible") is not.
     */
    public record Detachment(Ref creator, Ref target, Ref consumer) {
    }

    /**
     * One edge rule 4 drew: a callback a constructor stored, and the method of the holding class that runs it.
     *
     * <p>Recorded for the same reason {@link Detachment} is. Rule 3's list is the exact set of places a round
     * trip can hide <em>from</em> this scan; this one is the exact set of places the scan says a stored callback
     * is run — so "the fetch happens on a job now" is a claim with an answerable form, and a reader who doubts
     * the inventory can be shown the invoker rather than told about the rule.
     *
     * @param invoker  the method of the holding class that calls the seam
     * @param callback the implementation method the constructor was given
     * @param sam      the functional-interface method both sides are joined through
     */
    public record StoreLink(Ref invoker, Ref callback, String sam) {

        @Override
        public String toString() {
            return invoker + " runs " + callback + " through " + sam;
        }
    }

    /**
     * The indices of calls whose target is a lambda that its creator hands away rather than runs.
     *
     * <p>Two ways that happens and both are needed. One is a declared consumer — {@code cutting} for our own
     * helpers, {@code elsewhere} for anyone else's. The other is <b>a constructor</b>, because a constructor
     * stores what it is given: the chain that made this clause necessary is {@code ControllerSyncGateway}'s,
     * whose two-argument form delegates {@code this(client, projectSpace, client::history)}, and without the
     * clause every method that could ever obtain that gateway read as reaching the network. It does not: it
     * reaches a <em>field</em> holding a reference to it, and whoever calls that field is a different question
     * from whoever built the object — a question {@link #linkStoredCallbacks} now answers, for the methods of
     * the class that did the storing, rather than leaving the callback with no caller at all.
     *
     * <p>The lambda being consumed is the nearest preceding {@code invokedynamic} with a resolved implementation
     * method. "With a resolved implementation" is what skips a string-concatenation bootstrap, which has no
     * implementation method and routinely sits between a lambda and the call that takes it — the task name in
     * {@code run(shell, "Checking out " + id + "…", () -> …)} is exactly that.
     */
    private static Map<Integer, ClassFile.Call> cutIndices(List<ClassFile.Call> calls, Set<Ref> cutting,
                                                           Set<String> elsewhere) {
        Map<Integer, ClassFile.Call> cut = new HashMap<>();
        for (int i = 0; i < calls.size(); i++) {
            ClassFile.Call call = calls.get(i);
            boolean consumes = call.owner() != null
                    && ("<init>".equals(call.name())
                            || cutting.contains(new Ref(call.owner(), call.name(), call.descriptor()))
                            || elsewhere.contains(call.owner() + "#" + call.name()));
            if (!consumes) {
                continue;
            }
            // Walk back over the RUN of adjacent lambdas, not just the nearest one. A method can take several
            // functional arguments and hand all of them away together — ViewRefresh.into takes three, a read, a
            // render and a failure handler — and cutting only the last of them left the read attributed to the
            // method that dispatched it, which is how a view that had just been fixed went on reading as frozen.
            // The walk still stops at the first thing that is not a lambda, so an unrelated one built earlier and
            // used later is untouched.
            for (int j = i - 1; j >= 0; j--) {
                ClassFile.Call before = calls.get(j);
                if (before.kind() != ClassFile.Kind.DYNAMIC) {
                    break;
                }
                if (before.owner() != null) {
                    cut.put(j, call);   // a concatenation bootstrap has none, and is skipped rather than ending it
                }
            }
        }
        return cut;
    }

    /**
     * Rule 4: joins each constructor-stored callback to the methods of the storing class that invoke its seam.
     *
     * <p>{@code stored} maps the storing class to the callbacks its constructors took, keyed by the
     * functional-interface method each one implements. A body of that class calling that method runs that
     * callback, so the edge is drawn — {@code HistoryTreeContentProvider.lambda$fetch$0}, which is the body of
     * the read {@code ViewRefresh} runs, to {@code HistoryBrowserView.operationsOf}.
     *
     * <p>The match is on the <b>declared</b> receiver and the method name, with no hierarchy walk: a stored
     * {@code OperationSource} is invoked through {@code OperationSource}, because a field typed as the interface
     * is the only way to call it. A cast to something else before the call would be missed, which is the same
     * limit the {@code elsewhere} matching has and for the same reason — there is no hierarchy to walk for a
     * class that does not exist until runtime.
     */
    private static List<StoreLink> linkStoredCallbacks(Map<String, Map<String, Set<Ref>>> stored,
                                                       Map<Ref, List<ClassFile.Call>> bodies,
                                                       Map<Ref, List<Ref>> forward) {
        List<StoreLink> links = new ArrayList<>();
        for (Map.Entry<Ref, List<ClassFile.Call>> entry : bodies.entrySet()) {
            Map<String, Set<Ref>> bySam = stored.get(entry.getKey().owner());
            if (bySam == null) {
                continue;
            }
            for (ClassFile.Call call : entry.getValue()) {
                if (call.owner() == null || call.kind() == ClassFile.Kind.DYNAMIC) {
                    continue;   // the site that CREATED a callback is rule 3's business, not this one's
                }
                String sam = call.owner() + "#" + call.name();
                for (Ref callback : bySam.getOrDefault(sam, Set.of())) {
                    forward.get(entry.getKey()).add(callback);
                    links.add(new StoreLink(entry.getKey(), callback, sam));
                }
            }
        }
        return links;
    }

    private static List<Ref> resolve(ClassFile.Call call, Map<String, ClassFile> classes,
                                     Map<String, Set<String>> directSubtypes,
                                     Map<Ref, List<ClassFile.Call>> bodies) {
        List<Ref> targets = new ArrayList<>();
        Ref exact = new Ref(call.owner(), call.name(), call.descriptor());
        if (bodies.containsKey(exact)) {
            targets.add(exact);
        } else {
            // Declared on a supertype and inherited: walk up until the body appears. One target, because the
            // first body found up the chain is the one this call runs.
            for (String up = classes.get(call.owner()).superName; up != null && classes.containsKey(up);
                    up = classes.get(up).superName) {
                Ref inherited = new Ref(up, call.name(), call.descriptor());
                if (bodies.containsKey(inherited)) {
                    targets.add(inherited);
                    break;
                }
            }
        }
        if (call.kind() == ClassFile.Kind.VIRTUAL || call.kind() == ClassFile.Kind.INTERFACE) {
            Deque<String> pending = new ArrayDeque<>(directSubtypes.getOrDefault(call.owner(), Set.of()));
            Set<String> seen = new HashSet<>(pending);
            while (!pending.isEmpty()) {
                String subtype = pending.poll();
                Ref override = new Ref(subtype, call.name(), call.descriptor());
                if (bodies.containsKey(override)) {
                    targets.add(override);
                }
                for (String deeper : directSubtypes.getOrDefault(subtype, Set.of())) {
                    if (seen.add(deeper)) {
                        pending.add(deeper);
                    }
                }
            }
        }
        return targets;
    }

    private static boolean ours(String internalName, List<String> ourNames) {
        return ourNames.stream().anyMatch(internalName::startsWith);
    }

    /** Every method that reaches a call matching {@code primitive}, including the ones that make it directly. */
    public Set<Ref> reaching(Predicate<ClassFile.Call> primitive) {
        Set<Ref> found = new TreeSet<>(seeds(primitive));
        Deque<Ref> pending = new ArrayDeque<>(found);
        while (!pending.isEmpty()) {
            for (Ref caller : backward.getOrDefault(pending.poll(), Set.of())) {
                if (found.add(caller)) {
                    pending.add(caller);
                }
            }
        }
        return found;
    }

    /** Everything callable from a method {@code from} accepts, following edges forwards. */
    public Set<Ref> reachableFrom(Predicate<Ref> from) {
        Set<Ref> found = new TreeSet<>(bodies.keySet().stream().filter(from).toList());
        Deque<Ref> pending = new ArrayDeque<>(found);
        while (!pending.isEmpty()) {
            for (Ref next : forward.getOrDefault(pending.poll(), List.of())) {
                if (found.add(next)) {
                    pending.add(next);
                }
            }
        }
        return found;
    }

    /** The methods that make a {@code primitive} call themselves — the seed of {@link #reaching}. */
    public Set<Ref> seeds(Predicate<ClassFile.Call> primitive) {
        Set<Ref> seeds = new TreeSet<>();
        bodies.forEach((method, calls) -> {
            if (calls.stream().anyMatch(primitive)) {
                seeds.add(method);
            }
        });
        return seeds;
    }

    /**
     * A shortest call chain from {@code from} to a method that makes a {@code primitive} call, or empty when
     * there is none.
     *
     * <p>This is for the failure message and it is not decoration. "{@code WorkspaceLabelProvider.getText}
     * reaches the network" is a claim a reader cannot act on or check; the chain through to the socket is both
     * the diagnosis and the only way to tell a real path from an artefact of the hierarchy analysis — which is
     * how the first run's oddest-looking entries were confirmed rather than argued about.
     */
    public List<Ref> pathTo(Ref from, Predicate<ClassFile.Call> primitive) {
        Set<Ref> seeds = seeds(primitive);
        Map<Ref, Ref> cameFrom = new HashMap<>();
        cameFrom.put(from, null);
        Deque<Ref> pending = new ArrayDeque<>(List.of(from));
        while (!pending.isEmpty()) {
            Ref at = pending.poll();
            if (seeds.contains(at)) {
                List<Ref> chain = new ArrayList<>();
                for (Ref step = at; step != null; step = cameFrom.get(step)) {
                    chain.add(0, step);
                }
                return chain;
            }
            for (Ref next : forward.getOrDefault(at, List.of())) {
                if (!cameFrom.containsKey(next)) {
                    cameFrom.put(next, at);
                    pending.add(next);
                }
            }
        }
        return List.of();
    }

    /** One call instruction and the method whose body makes it. */
    public record Site(Ref in, ClassFile.Call call) {
        @Override public String toString() {
            return in + " calls " + call.owner() + "#" + call.name();
        }
    }

    /**
     * Every call matching {@code predicate}, with the method it is made from.
     *
     * <p>{@link #seeds} answers "which methods make such a call", which is what a reachability question needs.
     * This answers "which calls are they", which is what a question about the call's own operands needs — and
     * the operand that matters here is an {@code invokedynamic}'s <em>implementation</em> method. A method
     * reference handed to a named functional interface records both in its bootstrap, so asking for the sites
     * whose {@link ClassFile.Call#sam()} is a given interface method yields its callbacks exactly, with no
     * dataflow. {@code SessionListenerCallbacksMarshalTest} is built on that and could not have been while the
     * seam it checks took a raw {@code Runnable}.
     */
    public List<Site> callsMatching(Predicate<ClassFile.Call> predicate) {
        List<Site> found = new ArrayList<>();
        bodies.forEach((method, calls) -> calls.stream().filter(predicate)
                .forEach(call -> found.add(new Site(method, call))));
        return found;
    }

    /** Whether any method in {@code candidates} calls {@code target}. */
    public boolean calledFromAny(Ref target, Set<Ref> candidates) {
        return backward.getOrDefault(target, Set.of()).stream().anyMatch(candidates::contains);
    }

    public boolean isLambdaBody(Ref method) {
        return method.name().startsWith("lambda$");
    }

    /** Our own classes a call named but no root supplied — the graph's own statement that it is incomplete. */
    public Set<String> unresolved() {
        return unresolved;
    }

    public int classFilesRead() {
        return classesRead;
    }

    public int methodCount() {
        return bodies.size();
    }

    /*
     * These two are package-private DELIBERATELY, and were nearly published by accident.
     *
     * Making this class public (ADR 0020) was done by a script over every package-private member, because the
     * four in-repo callers used nearly all of them. These two they do not use at all — they were unused before
     * the move too — so publishing them would have added API with no consumer to a surface whose cost is the
     * reason the decision took three tiers. Left at their original visibility instead of deleted: an unused
     * accessor on a graph is a plausible affordance, and removing one is a separate judgement from publishing it.
     */

    Set<String> classNames() {
        return classes.keySet();
    }

    boolean declares(Ref method) {
        return bodies.containsKey(method);
    }
}
