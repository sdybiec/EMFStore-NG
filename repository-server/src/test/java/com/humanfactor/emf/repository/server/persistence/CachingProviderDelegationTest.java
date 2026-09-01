package com.humanfactor.emf.repository.server.persistence;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * <b>{@link CachingPersistenceProvider} must override every method of {@link PersistenceProvider}, including
 * the {@code default} ones.</b>
 *
 * <p>A decorator that misses an <em>abstract</em> method does not compile. A decorator that misses a
 * {@code default} method compiles, runs, and silently answers the interface's default — which for this
 * interface means {@code Optional.empty()}, {@code Set.of()}, {@code ""} or a no-op. The delegate's real value
 * is never consulted and nothing anywhere reports a problem.
 *
 * <p>That is not hypothetical. This class dropped <b>seven</b> capabilities that way — per-project metamodel
 * content (ADR 0008/0014) and the entire metamodel catalog — for as long as it existed. It went unnoticed
 * because nothing constructed the caching provider in a running server; the moment the snapshot cache was
 * actually wired, metamodel upload started reading back {@code null} and the catalog started reporting itself
 * empty. Two defects hid each other: an unreachable component cannot exhibit its own bugs.
 *
 * <p>So the rule is checked structurally rather than trusted. Adding a {@code default} method to
 * {@link PersistenceProvider} and forgetting the delegation fails here, at the moment it is written, instead of
 * silently narrowing every cached deployment.
 */
class CachingProviderDelegationTest {

    @Test
    void theCachingDecoratorDelegatesEveryInterfaceMethod() {
        List<String> notOverridden = Arrays.stream(PersistenceProvider.class.getMethods())
                .filter(m -> !Modifier.isStatic(m.getModifiers()))
                .filter(m -> !declaredOn(CachingPersistenceProvider.class, m))
                .map(CachingProviderDelegationTest::signature)
                .distinct()
                .sorted()
                .toList();

        assertEquals(List.of(), notOverridden,
                "CachingPersistenceProvider does not override these PersistenceProvider methods. If a method is "
                        + "`default`, the omission compiles and the decorator silently answers the interface's "
                        + "empty default instead of the store's real value — which is how this class lost the "
                        + "metamodel catalog. Delegate each one to `delegate`");
    }

    /** A sanity check on the check: the interface really does carry defaults that could be missed. */
    @Test
    void theInterfaceHasDefaultMethodsForThisRuleToBeAbout() {
        long defaults = Arrays.stream(PersistenceProvider.class.getMethods())
                .filter(Method::isDefault)
                .count();
        assertEquals(true, defaults > 0,
                "PersistenceProvider has no default methods, so this guard is checking nothing — if the "
                        + "interface changed shape, retire the guard deliberately rather than leaving it green");
    }

    private static boolean declaredOn(Class<?> type, Method target) {
        return Arrays.stream(type.getDeclaredMethods())
                .anyMatch(m -> m.getName().equals(target.getName())
                        && Arrays.equals(m.getParameterTypes(), target.getParameterTypes()));
    }

    private static String signature(Method m) {
        return m.getName() + "("
                + String.join(", ", new TreeSet<>(Arrays.stream(m.getParameterTypes())
                        .map(Class::getSimpleName).toList())) + ")";
    }
}
