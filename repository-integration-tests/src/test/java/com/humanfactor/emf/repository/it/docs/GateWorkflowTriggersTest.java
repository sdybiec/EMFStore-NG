package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Can each gate workflow's {@code push:} trigger match anything?
 *
 * <h2>Why this exists</h2>
 * All six gate workflows carried {@code branches: [main]}. This repository has one branch, it is the default
 * branch, and it is not named {@code main} — so none of them had ever run on a push. {@code supply-chain} had
 * fired exactly once in its life, on the v0.1.0 tag, via its separate {@code tags: ["v*"]}.
 *
 * <p>The cost was not the idle runners. {@code supply-chain} pinned {@code aquasecurity/trivy-action@0.24.0},
 * a tag that has never existed (every release of that action is tagged {@code v0.24.0}), so the job died in
 * <em>Set up job</em> before checkout — and nothing noticed for two weeks, because the workflow containing it
 * never fired. An unresolvable pin inside a trigger that matches nothing is undetectable by construction: the
 * outer absence hides the inner one, and from inside the YAML both read as correct.
 *
 * <p>Nothing in this repository asked the question. {@code ContainerBuildTest} reads {@code supply-chain.yml}
 * and checks a <em>step body</em> for {@code refs/tags/}; no check read an {@code on:} block. The roster of CI
 * checks is derived from these files by {@code run-ci-tiers.mjs} and is correct about what is declared — which
 * is a different claim from what runs.
 *
 * <h2>Why a universal filter and not the right branch name</h2>
 * A literal branch list is the defect, so the repair is not a better literal: any name can be renamed out from
 * under it, silently, and the filter goes back to matching nothing. The assertion is therefore that a gate's
 * push filter matches <em>every</em> branch, which is a property no rename can take away.
 *
 * <p>{@link #theMatcherRejectsTheFiltersThatWentDark()} is the reason to believe this test rather than assume
 * it. The obvious repair — swap {@code [main]} for {@code ['*']} — reproduces the original bug exactly: a
 * GitHub branch-filter glob does not match {@code /}, and the default branch here has one. That corpus below
 * contains a slashed name for precisely that reason.
 */
class GateWorkflowTriggersTest {

    /**
     * The gate workflows, named rather than pattern-matched. A pattern over the directory would also swallow
     * {@code flake-hunt} and {@code desktop-installers} (both dispatch-only), which are deliberately not
     * push-triggered; naming these makes a silently-removed push trigger a failure rather than a smaller scan.
     *
     * <p>Every name here is load-bearing in the other direction too. This set is what makes a gate's push
     * trigger un-droppable: taking {@code push:} off one of these files fails the population floor below, by
     * design, because a gate that does not fire on a push is the exact condition this class was written for.
     * Narrowing one of them to save CI minutes is therefore a change to what this check asserts, and belongs in
     * the ledger as a decision rather than in a commit as a tweak.
     *
     * <h2>The set was EMPTY from 2026-09-16 to 2026-12-18, and that was a recorded decision rather than decay</h2>
     * Superseded by the constant's own comment: the repository went public, Actions minutes stopped costing, and
     * one gate workflow fires on pushes to the default branch again. What follows is the earlier state, kept
     * because the floor it explains still applies.
     * Every gate lost its {@code push:} trigger that day to stop spending included Actions minutes per commit.
     * Nothing in this repository now runs CI on a push, and because the default branch <em>is</em> the working
     * branch and pull requests are not in use, nothing runs on a pull request either until one is opened.
     *
     * <p>The floor below is written so an empty set is legal but a <b>silently shrinking</b> one is not: the
     * assertions that remain still apply to any workflow that keeps a push trigger, which is what this class was
     * really built to protect. The original defect was never "a gate is missing"; it was <b>a push filter that
     * looks like it matches and does not</b>, and that trap is still armed for the next workflow to declare one.
     * {@code supply-chain} is the live case — it keeps {@code tags: ["v*"]} with no {@code branches:}, which
     * fires on tags only, and the rule below checks that this is deliberate rather than a half-removed filter.
     *
     * <p>Restoring a gate means putting its name back here and its {@code push:} block back in the YAML,
     * together. The pairing is the point: this set is the record of which workflows are <em>supposed</em> to
     * gate a push, so a trigger deleted without touching this file still fails.
     *
     * <h2>{@code windows-build.yml} was removed from this set on 2026-09-16, by decision</h2>
     * It became pull-request and dispatch only then (dispatch only from 2026-12-11, when Windows was taken off pull
     * requests by decision, and on pull requests again from 2026-12-12, once the repository was public), to stop spending ~20 included Actions minutes per commit (it
     * bills at 2x). This is exactly the change the paragraph above says to raise rather than apply, so it was
     * raised and then decided, and the entry is in the ledger.
     *
     * <p>The cost is narrower than it looks, and getting that right took a measurement rather than a glance.
     * {@code supply-chain}'s {@code sbom-scan-sign} job runs the same {@code mvn verify} over the same reactor
     * on {@code ubuntu-latest}, on every push. On {@code 2fc3cdf} both went red for one cause and the Linux job
     * reported it six minutes sooner — so dropping this trigger does not stop the reactor running per push, it
     * stops the reactor running <em>on Windows</em> per push. What that leaves unguarded is the
     * platform-specific class alone: a {@code \} separator that makes a path filter match nothing, a literal
     * classpath {@code Path.of} rejects, a stop that does not wait.
     *
     * <p>Still worth stating, because "it runs on PRs" is weaker here than it sounds: this repository's default
     * branch <em>is</em> the working branch, so with no pull request open the tier does not run at all, and it
     * is the one tier {@code ci-tiers.mjs} cannot substitute for locally.
     */
    /*
     * ci.yml since 2026-12-18, by the owner's decision (ledger, "CI simplification, phase 2"): the six gate
     * workflows became the jobs of one, and that one fires on pushes to the DEFAULT BRANCH, so a merge is tested,
     * and on release tags, where its java job signs the image. Not on every branch: a branch is gated by its pull
     * request. So its rule is not EVERY_BRANCH but DEFAULT_BRANCH, checked below with the same matcher.
     */
    private static final Set<String> GATES = Set.of("ci.yml");

    /**
     * The repository's default branch (CLAUDE.md, "The {@code main} branch": created at {@code 42a43aaa} and the
     * default). The 2026-09 defect was a filter naming a branch that did not exist; this one names the branch the
     * merges land on, and the matcher test below still proves a literal matches only itself.
     */
    private static final String DEFAULT_BRANCH = "main";

    /**
     * Deliberately tag-only: these fire on {@code v*} and must not fire on a branch. Exempt from the branch
     * rule, but the exemption is <em>checked</em> below rather than granted.
     *
     * <p>{@code release.yml} because publishing from a branch is the one thing it must never do.
     * {@code supply-chain.yml} joined on 2026-09-16 when its branch half was removed to stop paying for the
     * whole reactor per commit; its tag half stays because a release must still be scanned, signed and gated.
     * For that file the check runs in the opposite direction from release.yml's — a {@code branches:} filter
     * reappearing there would silently restore the per-commit cost the removal bought. It left this set on
     * 2026-12-18, when its jobs moved into {@code ci.yml}, which fires on tags itself.
     */
    private static final Set<String> TAG_ONLY = Set.of("release.yml");

    /**
     * Branch names a gate's filter must all match. The slashed one is the whole point: {@code '*'} does not
     * cross a {@code /}, so a filter that looks universal can still miss this repository's own branch.
     */
    private static final List<String> EVERY_BRANCH = List.of(
            "main",
            "claude/emf-repository-spec-g0h856",
            "release/0.1.x",
            "wip");

    @Test
    void everyGateWorkflowFiresOnEveryBranch() {
        Map<String, Push> byFile = pushTriggers();

        // Population floor, in two parts now that GATES can legally be empty.
        //
        // First: the parser must still work. Every assertion here is built on `byFile`, so a scan that finds
        // nothing agrees with everything — and the hand-written parser in this class is exactly the kind of
        // thing that stops matching after a YAML reshuffle. release.yml and ci.yml both declare a
        // push trigger and are not going to stop, so requiring them proves the reader still reads.
        assertTrue(byFile.size() >= 2,
                "the push-trigger parser found " + byFile.size() + " workflow(s), so it has probably stopped "
                        + "matching: at least release.yml and ci.yml declare push triggers. A parser "
                        + "that finds nothing passes every check below it. Found: " + byFile.keySet());

        // Second: everything GATES names must be there. Empty is legal (see the class javadoc — every gate's
        // push trigger was removed by decision), but a name left here whose trigger is gone is a gate that
        // went dark without the decision being recorded, which is the condition this class exists for.
        List<String> missing = new ArrayList<>();
        for (String gate : GATES) {
            if (!byFile.containsKey(gate)) {
                missing.add(gate);
            }
        }
        assertTrue(missing.isEmpty(),
                "these gate workflows have no push: trigger this test could read — either the trigger is gone "
                        + "or the parser in this class stopped matching, and both are failures: " + missing);
        for (String tagOnly : TAG_ONLY) {
            assertTrue(byFile.containsKey(tagOnly),
                    tagOnly + " has no push: trigger this test could read");
        }

        List<String> wrong = new ArrayList<>();
        for (Map.Entry<String, Push> entry : byFile.entrySet()) {
            String file = entry.getKey();
            Push push = entry.getValue();

            if (TAG_ONLY.contains(file)) {
                // The exemption, verified rather than assumed. release.yml fires on tags and must NOT name a branch
                // filter, because publishing from a branch is the thing it must never do.
                assertFalse(push.branches().isPresent(),
                        file + " declares a branch filter, so it would fire on branch pushes: "
                                + push.branches().orElse(List.of()));
                assertTrue(push.tags().isPresent(), file + " must fire on tags");
                continue;
            }

            if (GATES.contains(file)) {
                // The gate: on the default branch, so a merge is tested, and on release tags, so a release is
                // scanned and signed. A branch filter that missed the default branch would gate nothing.
                if (push.branches().isEmpty()
                        || push.branches().get().stream().noneMatch(p -> matches(p, DEFAULT_BRANCH))) {
                    wrong.add(file + " must fire on pushes to " + DEFAULT_BRANCH + ", the default branch; its "
                            + "branch filter is " + push.branches().orElse(List.of()));
                }
                if (push.tags().isEmpty() || push.tags().get().stream().noneMatch(p -> matches(p, "v1.0.1"))) {
                    wrong.add(file + " must fire on release tags (v*), where its java job signs the image; its "
                            + "tag filter is " + push.tags().orElse(List.of()));
                }
                continue;
            }

            // Everything else with a push trigger is a gate, including one added after this test was written.
            if (push.branches().isEmpty()) {
                // No branches: key at all. That matches every branch — UNLESS tags: is present, in which case
                // GitHub matches tags only. That asymmetry is how deleting the line silently inverts the fix.
                if (push.tags().isPresent()) {
                    wrong.add(file + " names tags: but no branches:, so GitHub fires it on tags ONLY and it "
                            + "gates no branch at all");
                }
                continue;
            }

            List<String> unmatched = new ArrayList<>();
            for (String branch : EVERY_BRANCH) {
                if (push.branches().get().stream().noneMatch(p -> matches(p, branch))) {
                    unmatched.add(branch);
                }
            }
            if (!unmatched.isEmpty()) {
                wrong.add(file + " restricts pushes to " + push.branches().get()
                        + ", which does not match every branch; nothing matches " + unmatched
                        + ". A named branch is a filter that stops matching when the branch is renamed; use "
                        + "branches: ['**'], which cannot.");
            }
        }

        if (!wrong.isEmpty()) {
            fail("a gate workflow that matches no branch never runs, and everything inside it is then "
                    + "unfalsifiable:\n  " + String.join("\n  ", wrong));
        }
    }

    /**
     * The teeth, exercised rather than trusted — the same reason {@code ReleaseGate.java --self-test} exists.
     *
     * <p>Every line here is a filter someone would plausibly write. Two of them match nothing in this
     * repository, and one of those two is what the file said for two weeks.
     */
    @Test
    void theMatcherRejectsTheFiltersThatWentDark() {
        String slashed = "claude/emf-repository-spec-g0h856";

        assertFalse(matches("main", slashed), "a literal name matches only itself — this was the defect");
        assertFalse(matches("*", slashed),
                "'*' does not cross a '/', so the obvious repair reproduces the bug behind a filter that "
                        + "reads as if it matched everything");
        assertTrue(matches("**", slashed), "'**' crosses '/' — this is the property the fix buys");
        assertTrue(matches("claude/*", slashed), "'*' matches within one segment");
        assertFalse(matches("claude/*", "wip"), "…and not across segments it was not given");

        // And the whole-filter judgement, not just one pattern: a filter is only universal if it matches
        // every name in the corpus.
        assertFalse(universal(List.of("main")), "[main] is not universal");
        assertFalse(universal(List.of("*")), "['*'] is not universal — it misses every slashed branch");
        assertFalse(universal(List.of("main", "claude/*")), "a list of literals is not universal either");
        assertTrue(universal(List.of("**")), "['**'] is");
    }

    private static boolean universal(List<String> patterns) {
        return EVERY_BRANCH.stream().allMatch(b -> patterns.stream().anyMatch(p -> matches(p, b)));
    }

    /**
     * GitHub's ref-filter glob, narrowed: {@code **} crosses {@code /}, {@code *} and {@code ?} do not, and
     * everything else is literal.
     *
     * <p>The real syntax also has {@code +}, character classes and {@code !}. They are not implemented, and
     * that is safe in one direction only: an unimplemented metacharacter is treated literally, so this can
     * report "does not match" for a filter that really does. It cannot report a match that is not there, which
     * is the direction that would make this test pass vacuously.
     */
    private static boolean matches(String pattern, String ref) {
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < pattern.length(); i++) {
            if (pattern.startsWith("**", i)) {
                regex.append(".*");
                i++;
            } else if (pattern.charAt(i) == '*') {
                regex.append("[^/]*");
            } else if (pattern.charAt(i) == '?') {
                regex.append("[^/]");
            } else {
                regex.append(java.util.regex.Pattern.quote(String.valueOf(pattern.charAt(i))));
            }
        }
        return ref.matches(regex.toString());
    }

    /** What a workflow's {@code on: push:} says, or {@link java.util.Optional#empty()} where it says nothing. */
    private record Push(java.util.Optional<List<String>> branches, java.util.Optional<List<String>> tags) {
    }

    /** Every workflow carrying a {@code push:} trigger, by file name. */
    private static Map<String, Push> pushTriggers() {
        Map<String, Push> found = new LinkedHashMap<>();
        Path dir = repoRoot().resolve(".github").resolve("workflows");
        assertTrue(Files.isDirectory(dir), "no .github/workflows to read at " + dir);

        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".yml")).toList()) {
                parsePush(read(file)).ifPresent(p -> found.put(file.getFileName().toString(), p));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return found;
    }

    /**
     * Read {@code on:} → {@code push:} → {@code branches:} / {@code tags:} out of a workflow.
     *
     * <p>By indentation, because there is no YAML parser on this module's classpath and adding one for four
     * lines of structure is a dependency the offline build would have to carry. The population floor in the
     * test above is what makes that acceptable: if this stops matching, six named files go missing and the
     * test fails loudly instead of scanning nothing and agreeing with everything.
     */
    private static java.util.Optional<Push> parsePush(String yaml) {
        List<String> lines = yaml.lines().toList();
        int on = -1;
        for (int i = 0; i < lines.size(); i++) {
            // Bare `on:` at column 0. YAML 1.1 would read the key as the boolean true; we are reading text.
            if (lines.get(i).strip().equals("on:") && !lines.get(i).startsWith(" ")) {
                on = i;
                break;
            }
        }
        if (on < 0) {
            return java.util.Optional.empty();
        }

        java.util.Optional<List<String>> branches = java.util.Optional.empty();
        java.util.Optional<List<String>> tags = java.util.Optional.empty();
        boolean insidePush = false;
        boolean sawPush = false;

        for (int i = on + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || line.strip().startsWith("#")) {
                continue;
            }
            int indent = indentOf(line);
            if (indent == 0) {
                break;                                  // left the on: block
            }
            if (indent <= 2) {
                insidePush = line.strip().startsWith("push:");
                sawPush |= insidePush;
                continue;
            }
            if (!insidePush) {
                continue;
            }
            String body = line.strip();
            if (body.startsWith("branches:")) {
                branches = java.util.Optional.of(values(body.substring("branches:".length()), lines, i));
            } else if (body.startsWith("tags:")) {
                tags = java.util.Optional.of(values(body.substring("tags:".length()), lines, i));
            }
        }
        return sawPush ? java.util.Optional.of(new Push(branches, tags)) : java.util.Optional.empty();
    }

    /** A YAML sequence in either spelling: inline {@code [a, b]}, or {@code - a} on the lines beneath. */
    private static List<String> values(String rest, List<String> lines, int at) {
        List<String> out = new ArrayList<>();
        String inline = rest.strip();
        if (inline.startsWith("[")) {
            for (String item : inline.substring(1, inline.lastIndexOf(']')).split(",")) {
                if (!item.isBlank()) {
                    out.add(unquote(item.strip()));
                }
            }
            return out;
        }
        int indent = indentOf(lines.get(at));
        for (int i = at + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || line.strip().startsWith("#")) {
                continue;
            }
            if (indentOf(line) <= indent || !line.strip().startsWith("- ")) {
                break;
            }
            out.add(unquote(line.strip().substring(2).strip()));
        }
        return out;
    }

    private static String unquote(String s) {
        if (s.length() >= 2 && (s.startsWith("'") && s.endsWith("'") || s.startsWith("\"") && s.endsWith("\""))) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static int indentOf(String line) {
        int i = 0;
        while (i < line.length() && line.charAt(i) == ' ') {
            i++;
        }
        return i;
    }

    private static Path repoRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → the repo root is three parents up.
            Path testClasses = Path.of(
                    GateWorkflowTriggersTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return testClasses.getParent().getParent().getParent();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("cannot locate the test-classes directory", e);
        }
    }

    private static String read(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
