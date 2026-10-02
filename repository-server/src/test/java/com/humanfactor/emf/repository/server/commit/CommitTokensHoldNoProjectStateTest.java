package com.humanfactor.emf.repository.server.commit;

import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A recorded commit token holds an id and nothing reachable from a project.
 *
 * <p><b>This was the largest single retainer in a reported out-of-memory failure.</b> A 44,400-file
 * import into an embedded Vellum died in a 2 GB heap, and MAT's dominator tree named the chain
 * exactly: {@code RepositoryService -> commitTokens -> byProject -> ... -> Version -> snapshot ->
 * state -> elements}, one {@code InMemoryProject} element map retaining 378 MB inside a token store
 * retaining 495 MB. {@link CommitTokenStore#record} took a {@code Version}, a {@code Version}
 * carries its {@code Snapshot}, and a {@code Snapshot} carries the entire project — so every commit
 * left behind a complete copy of the library, for ever.
 *
 * <p>So the assertion is not about bytes, which would be a fixture's property rather than the
 * store's. It walks what the store actually references and fails if a project, a snapshot, a
 * version or a change package is reachable from it at all. That is the invariant; the 495 MB was
 * the symptom.
 */
class CommitTokensHoldNoProjectStateTest {

    /**
     * Reachable from the store and forbidden to be: anything that carries or implies model state.
     *
     * <p><b>Types, matched by assignability, rather than class names matched by equality.</b> The first
     * version of this set was six strings, and three things were wrong with it in a way that only
     * shows up when the set is read as a claim. {@code ModelElement} is an <em>interface</em>, and the
     * walk compares {@code getClass().getName()} — so that entry could never match anything and was
     * dead weight carried as coverage. {@code Project} was absent, and covered only by the accident of
     * {@code InMemoryProject} being enumerated beside it. And both concrete names had to be listed at
     * all only because the interfaces were not being used.
     *
     * <p>Naming the SPI types and testing {@code isInstance} fixes all three and makes the set
     * <b>derived where it matters</b>: a new implementation of {@code ModelElement} or {@code Project}
     * is forbidden the day it is written, with nothing to remember. That is the same reason the
     * {@code docs} tag is derived by a guard rather than hand-picked, and the same decay this
     * repository has recorded in a hand-maintained CI check list and in {@code SEAM_LIST}.
     *
     * <p>Two guards keep the set honest: {@link #no_forbidden_type_is_redundant_with_another()} fails
     * on an entry a broader entry already covers, and
     * {@link #and_the_walk_catches_a_foreign_implementation()} proves the assignability actually
     * generalises rather than only catching the one implementation that ships.
     */
    private static final List<Class<?>> FORBIDDEN = List.of(
            com.humanfactor.emf.repository.model.Project.class,
            com.humanfactor.emf.repository.model.ModelElement.class,
            com.humanfactor.emf.repository.version.Version.class,
            com.humanfactor.emf.repository.version.Snapshot.class,
            com.humanfactor.emf.repository.change.ChangePackage.class);

    @Test
    void a_thousand_recorded_tokens_reference_no_version_snapshot_or_project() {
        InMemoryCommitTokenStore store = new InMemoryCommitTokenStore();
        for (int commit = 0; commit < 1_000; commit++) {
            store.record("p", new CommitToken("token-" + commit),
                    VersionId.of("00000000-0000-4000-8000-%012d".formatted(commit)));
        }

        String found = firstForbiddenReachableFrom(store);
        assertNull(found, () -> "a commit token store must not reach model state, but it reaches " + found);
    }

    @Test
    void and_a_recorded_token_still_answers_with_the_version_it_committed() {
        // The half that must not break: dropping the Version is only safe because the id is enough
        // to find it again, which is what RepositoryService now does on the retry path.
        InMemoryCommitTokenStore store = new InMemoryCommitTokenStore();
        VersionId committed = VersionId.of("00000000-0000-4000-8000-00000000000a");
        CommitToken token = new CommitToken("retried");

        store.record("p", token, committed);

        assertEquals(committed, store.find("p", token));
        assertNull(store.find("p", new CommitToken("never-seen")), "an unknown token is a miss");
        assertNull(store.find("other", token), "tokens do not leak across projects");
    }

    @Test
    void and_the_first_record_still_wins() {
        InMemoryCommitTokenStore store = new InMemoryCommitTokenStore();
        CommitToken token = new CommitToken("once");
        VersionId first = VersionId.of("00000000-0000-4000-8000-000000000001");

        store.record("p", token, first);
        store.record("p", token, VersionId.of("00000000-0000-4000-8000-000000000002"));

        assertEquals(first, store.find("p", token), "exactly-once means the first answer stands");
    }

    @Test
    void and_the_walk_can_actually_find_something_forbidden() {
        // The guard on the guard. A reachability test that silently reaches nothing passes for the
        // wrong reason, which is the shape this project has been caught by repeatedly -- so this
        // hands the walk a holder of exactly what the store must not hold, and fails if it misses.
        // The null inside the map is deliberate. ArrayDeque refuses null, so queue.addAll(map.values())
        // on a map holding one threw a NullPointerException out of the walk -- measured in another
        // repository's copy of this code, on an EMF graph that had one. A null *field* was never the
        // problem: queue.add(null) threw inside the reflective try/catch below and was swallowed
        // there, which is why no fixture had caught this.
        // The map comes first so that it is walked before the project is found: a walk that returned
        // on the project would never reach it, and the null would prove nothing.
        record Holder(Map<String, Object> withANull,
                com.humanfactor.emf.repository.model.InMemoryProject project) { }
        Map<String, Object> holdingNull = new java.util.HashMap<>();
        holdingNull.put("nothing", null);
        String found = firstForbiddenReachableFrom(
                new Holder(holdingNull, new com.humanfactor.emf.repository.model.InMemoryProject()));

        assertTrue(found != null && found.contains("InMemoryProject"),
                "the walk must detect a project it can reach, but found " + found);
    }

    /**
     * The derivation generalises, which is the whole reason for naming types instead of class names.
     *
     * <p>The guard above hands the walk {@code InMemoryProject} — the one implementation that ships, and
     * the one the old string set named explicitly. Passing it proves nothing about assignability, because
     * an exact-name set catches it too.
     *
     * <p>So this hands over a {@link java.lang.reflect.Proxy}. Its class is generated at runtime and
     * named something like {@code jdk.proxy1.$Proxy12}, which <b>no set of class names could ever
     * contain</b> — the only thing that can catch it is asking whether it is a {@code ModelElement}. If
     * this passes, an implementation someone writes next year is covered before they have heard of this
     * test.
     */
    @Test
    void and_the_walk_catches_a_foreign_implementation() {
        com.humanfactor.emf.repository.model.ModelElement foreign =
                (com.humanfactor.emf.repository.model.ModelElement) java.lang.reflect.Proxy.newProxyInstance(
                        getClass().getClassLoader(),
                        new Class<?>[] { com.humanfactor.emf.repository.model.ModelElement.class },
                        (proxy, method, args) -> null);
        record Holder(com.humanfactor.emf.repository.model.ModelElement element) { }

        String found = firstForbiddenReachableFrom(new Holder(foreign));

        assertTrue(found != null && found.endsWith("ModelElement)"),
                "assignability must catch an implementation no name list could anticipate, but found " + found);
        assertTrue(found.contains("Proxy"),
                "the fixture must really be a runtime-generated class, or this proves nothing: " + found);
    }

    /**
     * No entry is covered by another, so the set cannot accumulate dead weight.
     *
     * <p>This is the assertion the old string set would have failed: {@code InMemoryProject} and
     * {@code InMemoryModelElement} were both listed beside the interfaces they implement. It is the same
     * rule {@code SerialVersionUidPinnedTest} applies to its own acknowledgements — an exemption the scan
     * no longer needs "is dead weight and should be deleted".
     */
    @Test
    void no_forbidden_type_is_redundant_with_another() {
        for (Class<?> entry : FORBIDDEN) {
            for (Class<?> other : FORBIDDEN) {
                if (entry != other && other.isAssignableFrom(entry)) {
                    throw new AssertionError(entry.getName() + " is already covered by " + other.getName()
                            + ", so listing it is dead weight — delete the narrower entry");
                }
            }
        }
        assertEquals(5, FORBIDDEN.size(), "the set shrank or grew; say why in the javadoc above");
    }

    /**
     * Walks every field reachable from {@code root} and names the first forbidden class it finds.
     *
     * <p>Reflective rather than a heap measurement on purpose. A megabyte threshold would pass for a
     * fixture small enough and tell us nothing about the store; "does a token reach a project" is the
     * property, and it is true or false at any size.
     */
    private static String firstForbiddenReachableFrom(Object root) {
        Deque<Object> queue = new ArrayDeque<>();
        Map<Object, Boolean> seen = new IdentityHashMap<>();
        queue.add(root);
        while (!queue.isEmpty()) {
            Object current = queue.poll();
            if (seen.put(current, Boolean.TRUE) != null) {
                continue;
            }
            Class<?> type = current.getClass();
            for (Class<?> forbidden : FORBIDDEN) {
                if (forbidden.isInstance(current)) {
                    return type.getName() + " (a " + forbidden.getSimpleName() + ")";
                }
            }
            if (type.isArray()) {
                if (!type.getComponentType().isPrimitive()) {
                    for (Object element : (Object[]) current) {
                        follow(queue, element);
                    }
                }
                continue;
            }
            if (current instanceof Map<?, ?> map) {
                map.forEach((key, value) -> {
                    follow(queue, key);
                    follow(queue, value);
                });
                continue;
            }
            if (current instanceof Collection<?> collection) {
                collection.forEach(element -> follow(queue, element));
                continue;
            }
            if (type.getName().startsWith("java.")) {
                continue; // boxed values, strings and the like carry nothing of ours
            }
            for (Class<?> level = type; level != null && level != Object.class;
                    level = level.getSuperclass()) {
                for (Field field : level.getDeclaredFields()) {
                    if (field.getType().isPrimitive()
                            || java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                        continue;
                    }
                    try {
                        field.setAccessible(true);
                        follow(queue, field.get(current));
                    } catch (ReflectiveOperationException | RuntimeException notReadable) {
                        // A field this JVM will not open is a field this test cannot judge. Skipped
                        // rather than failed: a false alarm here would be worse than a missed edge,
                        // and the fields that matter -- our own -- are all readable.
                    }
                }
            }
        }
        return null;
    }

    /**
     * Queues {@code next} unless it is null, which an {@code ArrayDeque} will not hold.
     *
     * <p>Not a nicety. {@code ArrayDeque} refuses null, so {@code queue.addAll(map.values())} on a
     * map holding one threw a {@code NullPointerException} <em>out of the walk</em>, which reports
     * nothing at all rather than reporting no finding. A null field was never the failure, because
     * {@code queue.add(null)} threw inside the reflective catch below and was swallowed as an
     * unreadable field -- so the two paths differed, and only the one with no catch could be seen.
     */
    private static void follow(Deque<Object> queue, Object next) {
        if (next != null) {
            queue.add(next);
        }
    }
}
