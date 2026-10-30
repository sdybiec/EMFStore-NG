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
     * <p><b>{@code a901f88} does not satisfy that, and the exception is recorded rather than hidden.</b> It was
     * reported green by the project owner and is <b>not resolvable in this clone</b> — not as a local object and
     * not on any of the five branches {@code origin} offers after a full {@code fetch --tags --prune}. The
     * reason to move the anchor anyway is that the alternative is worse: leaving it at {@code 01067c3} makes
     * every future status line assert a last-green commit that is no longer the last green, and a line that is
     * false is not improved by being checkable. So the gap stays derived and the <em>anchor's</em> provenance is
     * now a report rather than a commit — which is a weaker claim than this class was built for, and says so
     * here so the next reader does not have to rediscover it. Re-point this at the on-origin hash as soon as the
     * commit is pushed.
     */
    static final String LAST_GREEN = "`a901f88`";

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
