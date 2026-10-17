package com.humanfactor.emf.repository.it.docs;

import java.nio.file.Path;

/**
 * Path predicates by <b>segment</b>, for the checks in this package that walk the repository.
 *
 * <h2>Why this exists</h2>
 * These tests filtered paths with {@code p.toString().contains("/src/main/")} and its relatives. That is a bug on
 * any platform whose separator is not {@code /}: the substring never matches, the walk yields nothing, and a check
 * that finds nothing <em>passes</em>. A guard that reads the filesystem has to read it the way the filesystem
 * spells things.
 *
 * <p>Not theoretical. A Windows {@code mvn clean install} reported half the docs guards failing with "found 0" —
 * {@code DocLinksTest} could not find {@code docs/design/README.md}, {@code InvocationInventoryTest} read no
 * workflows, {@code ProductionControlReachabilityTest} resolved no classes — and the manifest's subject check
 * declared all 222 rows stale because no source was found under any module. Every one was this.
 *
 * <p>The population floors those tests carry are what turned a silent all-clear into a loud failure. They are the
 * reason this was a bug report rather than a green build hiding a dozen dead guards, and they are worth keeping in
 * mind when writing the next scan: <b>assert that the walk found the tree before asserting anything about it.</b>
 */
final class RepoPaths {

    private RepoPaths() {
    }

    /** Whether any segment of {@code path} is exactly {@code name}. */
    static boolean hasSegment(Path path, String name) {
        for (Path segment : path) {
            if (segment.toString().equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code path} contains all of {@code names} as segments, in any position. */
    static boolean hasAnySegment(Path path, String... names) {
        for (String name : names) {
            if (hasSegment(path, name)) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code first} and {@code second} appear as <em>consecutive</em> segments (e.g. {@code src/main}). */
    static boolean hasSegments(Path path, String first, String second) {
        for (int i = 0; i + 1 < path.getNameCount(); i++) {
            if (path.getName(i).toString().equals(first) && path.getName(i + 1).toString().equals(second)) {
                return true;
            }
        }
        return false;
    }

    /** Whether three named segments appear consecutively (e.g. {@code src/main/java}). */
    static boolean hasSegments(Path path, String first, String second, String third) {
        for (int i = 0; i + 2 < path.getNameCount(); i++) {
            if (path.getName(i).toString().equals(first)
                    && path.getName(i + 1).toString().equals(second)
                    && path.getName(i + 2).toString().equals(third)) {
                return true;
            }
        }
        return false;
    }

    /** Whether any segment ends with {@code suffix} — the RCP bundles live in directories named {@code *.tests}. */
    static boolean hasSegmentEndingWith(Path path, String suffix) {
        for (Path segment : path) {
            if (segment.toString().endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    /** Whether any segment is a dot-directory ({@code .git}, {@code .github}, …) — the usual "skip hidden" rule. */
    static boolean hasHiddenSegment(Path path) {
        for (Path segment : path) {
            if (segment.toString().startsWith(".")) {
                return true;
            }
        }
        return false;
    }

    /** Build output, in any module: {@code …/target/…}. */
    static boolean isBuildOutput(Path path) {
        return hasSegment(path, "target") || hasSegment(path, "node_modules");
    }

    /**
     * Whether {@code path} is under a test source root, in any of the shapes this tree uses.
     *
     * <p>{@code src/test}, {@code src/swt-test} and the RCP bundles' {@code *.tests} directories, plus any module
     * directory ending in {@code -test}. Collected here because three separate checks each had their own spelling
     * of it and they did not agree.
     */
    static boolean isTestSource(Path path) {
        if (hasSegments(path, "src", "test") || hasSegments(path, "src", "swt-test")) {
            return true;
        }
        if (hasSegmentEndingWith(path, ".tests")) {
            return true;
        }
        return hasSegmentEndingWith(path, "-test");
    }

    /** Whether {@code path} is under a main (production) source root: {@code src/main}. */
    static boolean isMainSource(Path path) {
        return hasSegments(path, "src", "main");
    }

    /**
     * A relative path spelled with {@code /}, whatever the platform's separator is — for comparing against a
     * literal, and for any message a person will read next to one.
     *
     * <h2>The third way this goes wrong</h2>
     * The other predicates here answer questions <em>about</em> a path. This one is for the case where a check
     * needs the path itself as a string, to test against a literal written the only way a literal can be written:
     * {@code rel.equals("repository-server/src/main/.../VellumSchema.java")}, or
     * {@code found.contains("docs/design/README.md")}. On Windows {@code relativize(p).toString()} hands back
     * {@code docs\design\README.md} and the comparison fails — so an exemption stops exempting and a required
     * document goes missing, both while the file sits exactly where it should.
     *
     * <p>That is a different failure from the two this class was written for, and it survived the sweep that
     * fixed those: it is not a {@code contains("/src/")} and not an absolute-versus-relative mix-up, so neither
     * pattern caught it. Worth stating plainly — the rule is not "avoid substring matching on paths", it is
     * <b>never let a path's spelling reach a comparison</b>. Where a literal is genuinely the clearest way to
     * name a file, put it through here and the spelling stops mattering.
     *
     * <p><b>The rule is now checked.</b> It was prose here for a while, and a test written afterwards reintroduced
     * the bug anyway — {@code relativize(source).toString().replace('/', '.')}, which failed a Windows
     * {@code mvn clean install} on {@code Class.forName} and took the twenty modules behind
     * {@code repository-server} with it. {@link NoPathSpellingReachesALiteralTest} fails any method that
     * relativizes a path and then reads the result as a string without normalising it first, so the next one is
     * caught on Linux instead of on somebody's workstation.
     */
    static String slashed(Path relative) {
        StringBuilder out = new StringBuilder();
        for (Path segment : relative) {
            if (out.length() > 0) {
                out.append('/');
            }
            out.append(segment);
        }
        return out.toString();
    }
}
