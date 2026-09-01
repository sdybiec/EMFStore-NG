package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Surefire 3 reads {@code -Dsurefire.failIfNoSpecifiedTests}, not {@code -DfailIfNoSpecifiedTests}. A command using
 * the unprefixed name does not relax anything: the run fails with <em>"No tests matching pattern ... were executed!"</em>
 * in the first module of the reactor that has no matching test.
 *
 * <p><b>Why this is guarded.</b> The {@code postgres-dialect} CI job existed to make
 * {@code PostgresStoreIntegrationTest} run — it provisions a real PostgreSQL 16 service and sets {@code POSTGRES_URL} —
 * and its own {@code mvn} line passed the unprefixed flag with {@code -am}. It therefore failed on
 * {@code repository-core}, the first module with no matching test, <em>before reaching the test it exists to run</em>.
 * The gate had been documented as the check on dialect-sensitive SQL, then given a CI job, and still never ran.
 *
 * <p>The shape is the one this repository's audit keeps finding: a control that exists, is documented, and is
 * unreachable — here one layer out from the code, in the command meant to invoke it. A wrong property name is silent
 * in exactly the way a missing call site is: nothing reports it, and the job's presence reads as coverage.
 *
 * <p>Scope is deliberately narrow. This asserts one decidable thing about one property whose misuse has already cost
 * a gate, rather than trying to validate every flag in every workflow.
 *
 * <p><b>Comment lines are skipped, and that is not a convenience.</b> The first version scanned whole files, and the
 * first thing it failed on was the comment added <em>to the workflow</em> explaining this very defect — which
 * necessarily quotes the wrong flag. A scanner that cannot tell an invocation from prose about an invocation leaves a
 * repository unable to document its own findings; the same shape has now bitten the dead-API sweep three times (prose
 * counted as calls, the ledger counted as documentation, javadoc counted as calls). A {@code -D} flag only does
 * anything on a command line, so only command lines are read.
 */
class SurefirePropertyNamesTest {

    private static final Path REPO = Path.of("..").toAbsolutePath().normalize();

    /** The unprefixed name, not preceded by {@code surefire.} — the form Surefire 3 ignores. */
    private static final Pattern UNPREFIXED = Pattern.compile("-D(?<!surefire\\.)failIfNoSpecifiedTests");

    /** Workflows and checked-in scripts: anything that invokes Maven on someone's behalf. */
    private static List<Path> invokers() throws IOException {
        try (Stream<Path> tree = Files.walk(REPO)) {
            return tree.filter(Files::isRegularFile)
                    .filter(p -> {
                        String s = p.toString();
                        return !s.contains("/target/") && !s.contains("/node_modules/") && !s.contains("/.git/")
                                && (s.contains("/.github/workflows/") || s.endsWith(".sh"));
                    })
                    .toList();
        }
    }

    @Test
    void noMavenInvocationUsesTheUnprefixedSurefireProperty() throws IOException {
        List<Path> files = invokers();
        // Anti-vacuity: if the walk found nothing, every assertion below is empty by construction.
        assertTrue(files.size() >= 5, "expected to find the workflows and scripts, found " + files.size());
        assertTrue(files.stream().anyMatch(p -> p.toString().endsWith("supply-chain.yml")),
                "the workflow whose Postgres job this guard exists for is not in the scanned set: " + files);

        List<String> offenders = new ArrayList<>();
        for (Path p : files) {
            int lineNo = 0;
            for (String line : Files.readString(p, StandardCharsets.UTF_8).split("\n")) {
                lineNo++;
                if (line.stripLeading().startsWith("#")) {
                    continue; // prose about an invocation is not an invocation; see the class javadoc
                }
                Matcher m = UNPREFIXED.matcher(line);
                while (m.find()) {
                    offenders.add(REPO.relativize(p) + ":" + lineNo + " " + m.group());
                }
            }
        }

        assertEquals(List.of(), offenders,
                "Surefire 3 reads -Dsurefire.failIfNoSpecifiedTests; the unprefixed form relaxes nothing, so a "
                        + "reactor build (-am) fails on the first module with no matching test, before running the "
                        + "test the command exists for");
    }
}
