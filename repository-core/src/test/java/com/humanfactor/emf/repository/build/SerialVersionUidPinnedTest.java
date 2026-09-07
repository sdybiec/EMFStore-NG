package com.humanfactor.emf.repository.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * Every serializable class in this module declares its own {@code serialVersionUID}.
 *
 * <h2>What goes wrong without this, which is not the failure anyone expects</h2>
 * A {@link Serializable} class that declares no {@code serialVersionUID} does not thereby have none — the JVM
 * computes one, by hashing the class's <b>own member signatures</b>: its fields, its constructors, and <em>its
 * methods</em>. So the identity such a class presents on the wire is a function of its API surface, and adding a
 * method to it silently changes what it claims to be. Every stream written by the old shape then fails to decode
 * against the new one, with an {@code InvalidClassException} naming two numbers and no hint as to why.
 *
 * <p>That is not hypothetical here and this test is not preventive. {@code FeatureOperation},
 * {@code ReferenceOperation} and {@code CreateDeleteOperation} were each one method short of it, and adding a single
 * accessor to the operation taxonomy broke {@code BinaryVersionCodecTest}'s legacy golden blob. The whole operation
 * graph is serialized into version snapshots and the durable pending log, so what was at stake was every project's
 * stored history, and the warning arrived from a module three away from the edit.
 *
 * <p>The repair for those three was to pin the value the JVM <em>had been</em> computing, recovered by compiling the
 * previous revision. That works once. What stops it recurring is asking the question on every build, which is what
 * this does — and the sweep that followed found three more classes in the same taxonomy standing in the same place:
 * {@code AttributeOperation}, {@code CompositeOperation} and {@code MReferenceMoveOperation}, all durable, all one
 * edit from the same outcome.
 *
 * <h2>Scope, and why it is this module</h2>
 * The persisted object graph lives here: operations, model elements, change packages, versions. A class outside it
 * that is serializable only by inheriting from {@code RuntimeException} carries the same fragility and none of the
 * cost, because nothing writes it to storage — so this asserts over the module that has something to lose rather
 * than over the tree, where it would mostly generate ceremony.
 *
 * <p>Records and enums are exempt because the language already decides their identity for them: an enum serializes
 * by name, and a record by its components, with a {@code serialVersionUID} that defaults to {@code 0L} and does not
 * move when a method is added. Interfaces hold no instance state and get no class descriptor.
 */
class SerialVersionUidPinnedTest {

    /**
     * The classes that would be caught, listed rather than only counted.
     *
     * <p>The message carries the fix as well as the finding, because the obvious repair is the wrong one: a fresh
     * {@code 1L} on a class that has already been persisted renames it just as surely as adding a method did, and
     * discards exactly the history this is meant to protect. The value has to be the one already in force.
     */
    @Test
    void everySerializableClassInTheDurableGraphPinsItsIdentity() throws Exception {
        List<Class<?>> unpinned = new ArrayList<>();
        for (Class<?> c : compiledClasses()) {
            if (!Serializable.class.isAssignableFrom(c) || exempt(c)) {
                continue;
            }
            try {
                c.getDeclaredField("serialVersionUID");
            } catch (NoSuchFieldException absent) {
                unpinned.add(c);
            }
        }

        assertEquals(List.of(), unpinned.stream().map(Class::getName).sorted().toList(), """

                These serializable classes declare no serialVersionUID, so the identity each presents on the wire \
                is a hash of its own member signatures — and the next method added to any of them silently \
                invalidates every stream already written from it. This module's classes are persisted into version \
                snapshots and the durable pending log, so that means stored project history.

                Do NOT fix this by writing `private static final long serialVersionUID = 1L;`. On a class that has \
                already been persisted, an invented value renames it exactly as adding a method would, and throws \
                away the history this is protecting. Recover the value the JVM has been computing and pin THAT:

                    git worktree add /tmp/pre HEAD
                    mvn -o -f /tmp/pre/pom.xml -pl repository-core -am -DskipTests compile
                    # then, against /tmp/pre/repository-core/target/classes:
                    ObjectStreamClass.lookupAny(TheClass.class).getSerialVersionUID()

                A brand-new class that has never been serialized anywhere is the one case where any value will do, \
                and 1L is the convention for it.""");
    }

    /**
     * The guard is only worth its build time if it can fail, so this asks it to.
     *
     * <p>A scan that silently matches nothing — a wrong directory, a classloader that declines, a filter that
     * excludes everything — passes the assertion above forever and reports the same clean bill of health as a tree
     * that is genuinely clean. This pins the population instead: the scan must actually reach the operation
     * taxonomy, and must actually be able to tell a pinned class from an unpinned one.
     */
    @Test
    void theScanReachesTheClassesItClaimsToCheck() throws Exception {
        List<Class<?>> found = compiledClasses();

        assertTrue(found.size() > 100,
                "the scan found " + found.size() + " classes, which is too few to be this module — it is looking "
                        + "in the wrong place, and its clean result means nothing");
        assertTrue(found.stream().anyMatch(c -> c.getName().endsWith(".operation.AttributeOperation")),
                "the scan did not reach the operation taxonomy, which is the durable graph it exists for");
        assertTrue(found.stream().anyMatch(c -> Serializable.class.isAssignableFrom(c) && !exempt(c)),
                "the scan matched no serializable class at all, so its filter excludes everything it should check");
    }

    /** Enums serialize by name and records by their components; interfaces get no class descriptor. */
    private static boolean exempt(Class<?> c) {
        return c.isInterface() || c.isEnum() || c.isRecord() || c.isSynthetic() || c.isAnonymousClass();
    }

    private static List<Class<?>> compiledClasses() throws IOException {
        Path root = Path.of("target", "classes");
        assertTrue(Files.isDirectory(root),
                "no compiled output at " + root.toAbsolutePath() + " — this test reads the module's own classes");
        List<Class<?>> classes = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".class")).toList()) {
                String name = root.relativize(p).toString()
                        .replace(java.io.File.separatorChar, '.')
                        .replaceAll("\\.class$", "");
                try {
                    classes.add(Class.forName(name, false, SerialVersionUidPinnedTest.class.getClassLoader()));
                } catch (Throwable notLoadable) {
                    // A class whose optional dependency is absent from this module's test classpath cannot be
                    // inspected; it is also not one this module persists. Skipped rather than failed, and the
                    // population assertion above is what keeps that from hollowing the scan out.
                }
            }
        }
        return classes;
    }
}
