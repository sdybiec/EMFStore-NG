package com.humanfactor.emf.repository.it.build;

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
 *   <li><b>…unless the creator handed it away.</b> A method that passes a lambda on is credited with dispatching
 *       the work, not doing it, and three cases say it did: the consumer is one of {@code cutting} (a helper
 *       whose job is to run work on another thread); the consumer is a <b>constructor</b>, which stores what it
 *       is given; or the consumer is code <b>we do not compile</b>, where nothing can be known about when or
 *       on what thread it runs. The lambda is identified by adjacency — the {@code invokedynamic} immediately
 *       before the call that consumes it — which is why {@link ClassFile.Call}s stay in bytecode order.</li>
 * </ol>
 *
 * <p>The third clause is the one that earns its keep, and it was added after reading what the second left behind.
 * A lambda handed to a JDK executor, an SWT {@code asyncExec} or an Eclipse job is being handed to a scheduler,
 * and crediting its work to the method that wrote it put ten methods on an inventory of display-thread freezes
 * that were nothing of the kind — a label provider, two conflict callbacks, a shutdown hook. The cost is a real
 * blind spot in the other direction: a lambda handed to {@code asyncExec}, which runs it right back on the
 * display thread, is cut by the same clause and its work goes uncounted.</p>
 *
 * <h2>What it over- and under-approximates</h2>
 * Over: CHA resolves a call to every implementation, so a seam with several implementations reaches the union of
 * them, and one method of an overload set standing in for another is possible where descriptors coincide after
 * erasure. Under: reflection, a service loader and a thread handed a bare {@code Runnable} are all invisible,
 * and so is anything in a module whose output is absent — which is why {@link #unresolved()} exists and why
 * callers are expected to fail on it rather than report a smaller answer.
 */
final class CallGraph {

    /** A method, as the constant pool spells it: internal class name, method name, descriptor. */
    record Ref(String owner, String name, String descriptor) implements Comparable<Ref> {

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

    private CallGraph(Map<String, ClassFile> classes, Map<Ref, List<Ref>> forward, Map<Ref, Set<Ref>> backward,
                      Map<Ref, List<ClassFile.Call>> bodies, Set<String> unresolved, int classesRead,
                      List<Detachment> detached) {
        this.classes = classes;
        this.forward = forward;
        this.backward = backward;
        this.bodies = bodies;
        this.unresolved = unresolved;
        this.classesRead = classesRead;
        this.detached = detached;
    }

    /** Every functional value rule 3 detached from its creator. */
    List<Detachment> detachments() {
        return detached;
    }

    /**
     * Reads every {@code .class} under {@code roots} and resolves the edges between them.
     *
     * @param roots    directories of compiled output
     * @param ourNames internal-name prefixes of the code this project compiles; only these get CHA, and only a
     *                 reference to one of these that is missing from {@code roots} counts as {@link #unresolved}
     * @param cutting  methods that run work on another thread; a lambda handed to one is detached from its
     *                 creator (see rule 3 above)
     * @param sameThread internal-name prefixes of code that runs what it is handed on the <em>calling</em>
     *                 thread, which exempts it from rule 3's "code we do not compile" clause
     */
    static CallGraph over(List<Path> roots, List<String> ourNames, Set<Ref> cutting, List<String> sameThread)
            throws IOException {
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
        for (Map.Entry<Ref, List<ClassFile.Call>> entry : bodies.entrySet()) {
            List<ClassFile.Call> calls = entry.getValue();
            Map<Integer, ClassFile.Call> cut = cutIndices(calls, cutting, ourNames, sameThread);
            List<Ref> targets = new ArrayList<>();
            for (int i = 0; i < calls.size(); i++) {
                ClassFile.Call call = calls.get(i);
                if (call.owner() == null || !ours(call.owner(), ourNames)) {
                    continue;
                }
                if (cut.containsKey(i)) {
                    ClassFile.Call consumer = cut.get(i);
                    detached.add(new Detachment(entry.getKey(),
                            new Ref(call.owner(), call.name(), call.descriptor()),
                            new Ref(consumer.owner(), consumer.name(), consumer.descriptor())));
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

        Map<Ref, Set<Ref>> backward = new HashMap<>();
        forward.forEach((caller, callees) ->
                callees.forEach(callee -> backward.computeIfAbsent(callee, k -> new HashSet<>()).add(caller)));
        return new CallGraph(classes, forward, backward, bodies, unresolved, read, detached);
    }

    /**
     * One functional value that rule 3 detached: who created it, what it runs, and what took it away.
     *
     * <p>The {@code consumer} is the field that matters and the reason this is recorded rather than discarded.
     * Every detachment is work this graph stops accounting for, so the set of consumers is <b>the exact list of
     * things that can hide a round trip from this scan</b> — and a list computed from the tree is answerable,
     * where the prose version ("a lambda handed to a scheduler is invisible") is not.
     */
    record Detachment(Ref creator, Ref target, Ref consumer) {
    }

    /**
     * The indices of calls whose target is a lambda that its creator hands away rather than runs.
     *
     * <p>Two ways that happens and both are needed. One is {@code cutting} — a method whose job is to run work
     * on another thread. The other is <b>a constructor</b>, because a constructor stores what it is given: the
     * chain that made this clause necessary is {@code ControllerSyncGateway}'s, whose two-argument form delegates
     * {@code this(client, projectSpace, client::history)}, and without the clause every method that could ever
     * obtain that gateway read as reaching the network. It does not: it reaches a <em>field</em> holding a
     * reference to it, and whoever calls that field is a different question from whoever built the object.
     *
     * <p>The lambda being consumed is the nearest preceding {@code invokedynamic} with a resolved implementation
     * method. "With a resolved implementation" is what skips a string-concatenation bootstrap, which has no
     * implementation method and routinely sits between a lambda and the call that takes it — the task name in
     * {@code run(shell, "Checking out " + id + "…", () -> …)} is exactly that.
     */
    private static Map<Integer, ClassFile.Call> cutIndices(List<ClassFile.Call> calls, Set<Ref> cutting,
                                                           List<String> ourNames, List<String> sameThread) {
        Map<Integer, ClassFile.Call> cut = new HashMap<>();
        for (int i = 0; i < calls.size(); i++) {
            ClassFile.Call call = calls.get(i);
            boolean consumes = call.owner() != null
                    && !ours(call.owner(), sameThread)
                    && ("<init>".equals(call.name())
                            || !ours(call.owner(), ourNames)
                            || cutting.contains(new Ref(call.owner(), call.name(), call.descriptor())));
            if (!consumes) {
                continue;
            }
            for (int j = i - 1; j >= 0; j--) {
                ClassFile.Call before = calls.get(j);
                if (before.kind() == ClassFile.Kind.DYNAMIC && before.owner() == null) {
                    continue;   // a concatenation bootstrap, which is how the task name gets built
                }
                if (before.kind() == ClassFile.Kind.DYNAMIC) {
                    cut.put(j, call);
                }
                break;          // adjacency, so an unrelated lambda built earlier and used later is not cut
            }
        }
        return cut;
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
    Set<Ref> reaching(Predicate<ClassFile.Call> primitive) {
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

    /** The methods that make a {@code primitive} call themselves — the seed of {@link #reaching}. */
    Set<Ref> seeds(Predicate<ClassFile.Call> primitive) {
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
    List<Ref> pathTo(Ref from, Predicate<ClassFile.Call> primitive) {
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

    /** Whether any method in {@code candidates} calls {@code target}. */
    boolean calledFromAny(Ref target, Set<Ref> candidates) {
        return backward.getOrDefault(target, Set.of()).stream().anyMatch(candidates::contains);
    }

    boolean isLambdaBody(Ref method) {
        return method.name().startsWith("lambda$");
    }

    /** Our own classes a call named but no root supplied — the graph's own statement that it is incomplete. */
    Set<String> unresolved() {
        return unresolved;
    }

    int classFilesRead() {
        return classesRead;
    }

    int methodCount() {
        return bodies.size();
    }

    Set<String> classNames() {
        return classes.keySet();
    }

    boolean declares(Ref method) {
        return bodies.containsKey(method);
    }
}
