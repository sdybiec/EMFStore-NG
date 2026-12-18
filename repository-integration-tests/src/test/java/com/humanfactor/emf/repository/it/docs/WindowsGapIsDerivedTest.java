package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>How long Windows has been red is arithmetic over this document, so this recomputes it.</b> The third
 * hand-maintained count in this project to drift, after the 51 CI checks and the {@code it/torture/} file count,
 * and the only one whose drift went unnoticed for eight entries.
 *
 * <h2>What drifted</h2>
 *
 * Every entry closes with a Windows status line, and from the 2026-10-09 entries onwards it carried a tally:
 * <i>"last green {@code 10a013e}, for the Nth entry running."</i> The word ordinal ran ...twelfth, thirteenth,
 * fourteenth and then <b>restarted at eleventh</b>, so four entries re-used 11–14 and every line after was four
 * low. It was typed, not computed, which is the whole of the defect.
 *
 * <h2>Why the fix is a different number rather than a corrected one</h2>
 *
 * The obvious repair — resume at the right ordinal — needs the seed, and <b>the seed is not recoverable from the
 * document.</b> The first tally says "seventh" against the sixth status line, in the nineteenth entry after the
 * green was recorded; the history is equally consistent with counting status lines plus one and with counting
 * entries from some entry nobody wrote down. That is the {@code it/torture/} failure exactly: a count that is
 * right with a derivation that cannot be checked, which this file's own CLAUDE.md calls the worse half.
 *
 * <p>So the quantity changed to one with <b>both ends in the document</b>: the ledger records the last green in
 * its own entry, <i>"Windows green at {@code <commit>}"</i> — see {@link #LAST_GREEN} for the commit it names
 * today — and the gap is the number of entries since it. That
 * is derivable, it is what the sentence claims, and it is what this test computes. The number therefore jumps
 * from 18 to 35 — <b>a change of definition and not a correction of the drift</b>, which was four and not
 * seventeen.
 *
 * <h2>What is enforced, and the half deliberately left alone</h2>
 *
 * Only the <b>newest</b> status line, because the ledger is append-only: the sixteen drifted lines stand as
 * written, with their explanation in the 2026-10-25 torture entry. Checking the newest is enough to make the
 * count checked rather than merely checkable — it is the line whoever is writing an entry has just typed, and
 * every line was once the newest.
 *
 * <p>The retired form is pinned by population rather than by position: sixteen lines carry a word ordinal and a
 * seventeenth would fail here. That is what stops the old habit coming back one entry at a time, which is how it
 * arrived.
 *
 * @see WindowsGapGuardDriftTest the replay that gives these comparisons their authority
 */
@Tag("docs")
class WindowsGapIsDerivedTest {

    private static final Path LEDGER =
            Path.of("..").toAbsolutePath().normalize().resolve("docs/design/design-note-audit-ledger.md");

    /**
     * The commit of the last green Windows run, written once so the anchor and every message quoting it cannot
     * disagree. Moving it is the intended way to reset the gap, and the entry that moves it has to exist in the
     * ledger with a matching heading or {@link #newestGap} refuses rather than deriving 0.
     *
     * <p>Was {@code 10a013e} until 2026-10-28, then {@code 01067c3}. That replacement was deliberately a commit
     * that is <b>on origin</b>: the run itself was on an unpushed local merge whose other parent had been
     * discarded, and anchoring on a hash nobody else can resolve would turn this derived count back into the
     * unverifiable one the whole class exists to replace.
     *
     * <p>Then {@code a901f886} (the branch head on {@code origin}, a merge commit), and now {@code 1c13949} —
     * an ordinary commit on this branch, pushed and resolvable by anyone with the repository. Two greens a few
     * hours apart, so the anchor moves twice in a day; that is the mechanism working rather than churn.
     *
     * <p>One lesson from the {@code a901f886} move is worth keeping, because it was nearly recorded the wrong
     * way round. That hash looked <em>unresolvable</em>: a {@code fetch --tags --prune} run minutes earlier did
     * not have it, and an argument was written for anchoring on a commit nobody could see. <b>The fetch was
     * simply earlier than the push.</b> A negative result about a remote is true only as of its fetch, and on a
     * branch somebody else is pushing to, "I checked and it is not there" is a statement about a moment rather
     * than about the world.
     *
     * <p>And now {@code cb712df}, after the longest gap this constant has measured — <b>56 entries</b>. The
     * commit before it is the one that taught this family of guards to refuse stale bytecode, which the same
     * Windows machine had just been handed; checked resolvable on {@code origin} before being written here,
     * per the paragraph above. Note what the green does <em>not</em> establish: a passing run is a run in which
     * the new freshness refusal never fired, so it says the reactor is clean there and says nothing about that
     * guard's behaviour on Windows.
     *
     * <p>And now {@code 7867342}, closing a gap of <b>33 entries</b> — the second longest this constant has
     * measured, after {@code cb712df}'s 56. It is the commit that fixed the second of two Windows-only defects
     * the same machine reported hours earlier, so for once the anchor move and the defect reports are one
     * episode rather than unrelated events. Checked resolvable on {@code origin} first, per the paragraph above.
     *
     * <p>What this green establishes is <b>unequal between the two fixes, and the asymmetry is the point.</b>
     * The path-absolutisation fix is genuinely <em>measured</em> by it: that assertion is drive-sensitive by
     * construction, so a green means the two sides agreed on a JVM where {@code getAbsoluteFile()} is not
     * identity. The javadoc-link fix is <b>not</b> measured by it and cannot be — it deletes the offending
     * {@code {@link}} text, so it defeats the error whether or not the stale output that exposed it was still
     * present, and a green run is consistent with the condition having been absent. A fix that removes a cause
     * unconditionally is verified by construction; only a recurrence could have refuted it, and pulling the fix
     * destroyed the condition that would have produced one.
     *
     * <p>And now {@code f6e9b9f}, after only <b>10 entries</b> — the shortest gap this constant has measured,
     * because the previous one was closed by a day of five reports and five fixes rather than by waiting. It is
     * also the first anchor to cover <em>both</em> Windows builds, the default reactor and the Tycho workbench,
     * reported green together.
     *
     * <p>What it establishes that no green before it could: the {@code swt.fragment} profiles are exercised on
     * a real Windows JDK. The five-platform table that justified them was produced in a Linux container by
     * overriding {@code os.name} and {@code os.arch}, which is a simulation of the activator and not of the
     * platform — this green is the first time {@code org.eclipse.swt.win32.win32.x86_64} has actually been
     * selected and resolved by the machine it is for.
     *
     * <p>What it still does not establish is the <b>JDK 21 toolchain profile</b>, and the reason is the
     * profile's own design: it activates on {@code (,21)} so that a JDK 21 build is unchanged. A green on a
     * JDK 21 Windows machine is therefore consistent with that profile never having run. Which JDK the
     * reporting build used was not stated, so the toolchain path remains verified only in this container.
     *
     * <p>And now {@code 48ac6d4}, after <b>14 commits</b> — the whole of ADR&nbsp;0020 step 6 and everything the
     * API-stability question grew into. The reason this one matters more than its gap suggests is that step 6
     * is a packaging change of exactly the family that produced four separate breakages in one day a week ago,
     * every one of them invisible here: it added a module with a hand-stated {@code Bundle-SymbolicName}, an
     * entry in the target definition under {@code missingManifest="error"}, a plugin in both features, an
     * {@code Import-Package} in two workbench manifests and the removal of another, a {@code requireFresh}
     * entry in the guard a Windows build failed on earlier this week — and an <b>exported package at version
     * 1.0.0 while its bundle stays 0.2.3</b>, which is the one change in the set whose entire purpose is to
     * alter what a resolver does. A Tycho resolve on another machine agreeing with this one is the only
     * evidence available that the version claim holds.
     *
     * <p>What this anchor does <b>not</b> cover is the one place where "test-only" is weaker reassurance than
     * usual. Three commits landed after it and none touches {@code src/main} — but one of them changes
     * {@code PowerCutFileSystem}, a harness that registers its own H2 {@code FilePath} scheme, holds channels
     * open, marks them dead and drops a page cache. Windows differs from Linux on precisely that ground:
     * open-file locking, and whether a file can be deleted while a handle is held. The change itself is a
     * {@code Thread} handler and a counter and is platform-neutral; the code it sits in is not.
     */
    /*
     * And now 9d4ddaf, after 7 commits. Kept as a comment rather than javadoc prose, so the history above stays
     * the history and this is the correction to it.
     *
     * 9d4ddaf is the first anchor known to have run the tests. 48ac6d4 cannot have: the javap lookup that
     * failed on every Windows machine arrived in 7e938e12, before it, so that green was a build. Nothing under
     * src/main changed between the two, so this run tests the production tree 48ac6d4 only built, and it ran the
     * three durability tests the 48ac6d4 note named as the place "test-only" was weak reassurance, on the
     * platform whose file locking they exercise. PowerCutTortureTest is torture-gated and did not run.
     *
     * It also settles the JDK 21 toolchain question the f6e9b9f paragraph left open, though from the run before
     * it: that red run's javap error printed java.home as C:\Program Files\Java\jdk-17.0.5, and its reactor
     * summary had com.vellum.rcp.ui built, so swt-kit-jdk21-toolchain, active below 21, resolved a toolchain and
     * compiled on Windows.
     */
    /*
     * And now 8cbb13b, two commits later: both Windows builds, the reactor and the workbench, reported green
     * after the workbench's UI tests had failed one class. 9d4ddaf was narrowed after the fact to "reactor
     * tested, workbench UI not". This is the first anchor reported after a workbench UI test failure, so its
     * green says the workbench's 142 UI tests passed on Windows, if that build ran them. The report said
     * "green", and the ledger entry gives the reasoning for reading it as tested.
     */
    /*
     * And now 5d391eea, the first anchor from the SINGLE-REACTOR build: one `mvn -Ptycho -B clean verify` at the root,
     * so "both builds" is one build now. It follows a red run at the commit before the cascade fix, whose seven UI
     * failures all traced to the workbench not being the foreground window; that run proved this command runs the UI
     * tests, which is why this green is read as tested. The ledger entry headed with it says what it covers.
     */
    /*
     * And now 2bff8c3c, the first anchor from GITHUB'S OWN WINDOWS RUNNER rather than from a report: `windows-build`,
     * dispatched on `main` on 2026-12-12, `mvn -B -ntp -e verify` over the default reactor — 29 modules, 5,051 tests,
     * none failing. It is NARROWER than the anchor it replaces: no `-Ptycho`, so the workbench and its UI tests did
     * not run on Windows, and 5d391eea remains the last commit at which they are known to have. The ledger entry
     * headed with it says so, and every status line after it carries both.
     */
    /*
     * And then 7cbf501, a descendant of 2bff8c3c on main (the second parent of the #22 merge, 172a8d0): GitHub's
     * windows-build job, `mvn -B -ntp -e verify` on windows-latest, the plain Maven reactor, with its surefire counts
     * reported by the run itself (5051 run, 0 failures, 0 errors, 101 skipped). So it is tested and, like 2bff8c3c,
     * narrower than 5d391eea: no Tycho build, no workbench bundles, no UI tests. The ledger entry headed with it says
     * so; a later single-reactor green on Windows is what would cover the workbench again.
     */
    /*
     * And then b6f0dd23, a descendant of 7cbf501 on main (the second parent of the #39 merge, d4b33276, with the same
     * tree): windows-build, `mvn -B -ntp -e verify` on windows-latest, the plain Maven reactor, 5101 run, 0 failures,
     * 0 errors, 101 skipped, summed from the run's own log. The same scope as 7cbf501, so still narrower than
     * 5d391eea; recorded for the 1.0.0 release, whose tag names this tree.
     */
    /*
     * And then 8777d1e3, the merge of #44 on main: the windows job of ci.yml, run by the push itself, the same
     * `mvn -B -ntp -e verify` windows-build ran, 5101 run, 0 failures, 0 errors, 101 skipped, summed from the run's
     * own log. The same scope as b6f0dd23; the first Windows green from a push to main.
     */
    static final String LAST_GREEN = "`8777d1e3`";

    /** The heading of the entry that recorded the last green Windows run — the anchor the gap is measured from. */
    static final String ANCHOR = "Windows green at " + LAST_GREEN;

    /** The retired form. Sixteen lines carry it; a seventeenth is the habit returning. */
    private static final int LEGACY_WORD_ORDINALS = 16;

    private static final Pattern WORD_ORDINAL = Pattern.compile("for the [a-z]+ entry running");
    private static final Pattern DERIVED_COUNT = Pattern.compile("\\b(\\d+) ledger entries ago\\b");

    /**
     * The newest Windows status line's claim against the arithmetic.
     *
     * @param derived the entries between the anchor entry and the one holding this line
     * @param stated  what the line says, or empty when it states no count
     */
    record Gap(int derived, OptionalInt stated, String line) {
    }

    /**
     * Recomputes the newest status line's gap from {@code lines}. Package-private and pure so the drift test can
     * feed it a synthetic ledger instead of mutating an append-only one.
     *
     * @throws IllegalStateException if the anchor entry or any status line is missing — a scan that finds nothing
     *                               must fail loudly rather than pass, which is this package's standing rule
     */
    static Gap newestGap(List<String> lines) {
        int anchorEntry = -1;
        int entries = 0;
        int newestEntry = -1;
        String newest = null;
        for (String line : lines) {
            if (line.startsWith("## ")) {
                entries++;
                if (line.contains(ANCHOR)) {
                    anchorEntry = entries;
                }
            } else if (line.startsWith("**Windows")) {
                newestEntry = entries;
                newest = line;
            }
        }
        if (anchorEntry < 0) {
            throw new IllegalStateException("no entry heading contains \"" + ANCHOR + "\". The gap is measured "
                    + "from the entry that recorded the last green run; without it there is nothing to measure "
                    + "from, and a guard that cannot find its anchor must say so rather than derive 0");
        }
        if (newest == null) {
            throw new IllegalStateException("no Windows status line found at all");
        }
        Matcher stated = DERIVED_COUNT.matcher(newest);
        return new Gap(newestEntry - anchorEntry,
                stated.find() ? OptionalInt.of(Integer.parseInt(stated.group(1))) : OptionalInt.empty(),
                newest);
    }

    /** Status lines still carrying the retired word ordinal. */
    static long wordOrdinals(List<String> lines) {
        return lines.stream().filter(l -> l.startsWith("**Windows")).filter(l -> WORD_ORDINAL.matcher(l).find())
                .count();
    }

    private static List<String> ledger() throws IOException {
        List<String> lines = Files.readAllLines(LEDGER, StandardCharsets.UTF_8);
        assertFalse(lines.isEmpty(), "read no ledger at " + LEDGER);
        return lines;
    }

    @Test
    void the_newest_entry_states_the_gap_the_document_derives() throws IOException {
        Gap gap = newestGap(ledger());

        assertTrue(gap.stated().isPresent(),
                "the newest Windows status line states no gap:\n  " + gap.line() + "\nIt should read \"last "
                        + "green " + LAST_GREEN + ", " + gap.derived() + " ledger entries ago\". The count is "
                        + "the part "
                        + "that makes the line a measurement rather than a note, and dropping it is how the "
                        + "previous tally stopped being checked");

        assertEquals(gap.derived(), gap.stated().getAsInt(),
                "the newest Windows status line says " + gap.stated().getAsInt() + " entries since the green and "
                        + "this document holds " + gap.derived() + ". Counted from the entry whose heading "
                        + "contains \"" + ANCHOR + "\" to the entry holding the line itself. Fix the line, not "
                        + "this test -- the arithmetic is the claim");
    }

    @Test
    void the_retired_word_ordinal_does_not_come_back() throws IOException {
        assertEquals(LEGACY_WORD_ORDINALS, wordOrdinals(ledger()),
                "the \"for the Nth entry running\" form is retired, because it was typed rather than derived and "
                        + "drifted by four without anyone noticing for eight entries. The " + LEGACY_WORD_ORDINALS
                        + " existing lines stand -- this document is append-only and a wrong number that has "
                        + "been explained is worth more than a silently corrected one -- so this count only ever "
                        + "moves when a new line revives the form");
    }
}
