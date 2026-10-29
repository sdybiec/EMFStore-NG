package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The replay that gives {@link WindowsGapIsDerivedTest} its authority.</b> It is a check over prose, and prose
 * checks fail in one characteristic way: they pass on everything, including the drift they were written for,
 * because a phrase moved or a separator differs. The count it guards drifted for eight entries under the eyes of
 * forty-eight other green docs guards, so "it compiles and the suite is green" is not evidence about it.
 *
 * <p>Deliberately carries no {@code docs} tag and names no document path: it reads nothing from disk, so it
 * belongs in the ordinary module pass rather than the tagged one. It also means the guard's logic is exercised
 * without writing to an append-only file, which is why the derivation is a pure function over lines.
 */
class WindowsGapGuardDriftTest {

    /** A ledger of {@code entries} entries, with the green recorded in the first and a status line in the last. */
    private static List<String> ledger(int entries, String closingLine) {
        List<String> lines = new java.util.ArrayList<>();
        lines.add("## 2026-10-02 — " + WindowsGapIsDerivedTest.ANCHOR + ", the first to reach the leak fix");
        lines.add("Reported green on the developer's workstation.");
        for (int i = 1; i < entries; i++) {
            lines.add("## 2026-10-" + (2 + i) + " — some entry");
            lines.add("Prose about something else entirely.");
            if (i == entries - 1) {
                lines.add(closingLine);
            }
        }
        return lines;
    }

    private static final String RIGHT = "**Windows is unchanged** — last green `01067c3`, 4 ledger entries ago.";

    // ---- the comparison on the newest line ----------------------------------------------------------------------

    @Test
    void a_line_stating_the_derived_gap_is_clean() {
        WindowsGapIsDerivedTest.Gap gap = WindowsGapIsDerivedTest.newestGap(ledger(5, RIGHT));
        assertEquals(4, gap.derived());
        assertEquals(OptionalInt.of(4), gap.stated());
    }

    /**
     * The drift itself, in the shape it actually took: the number stops tracking the document. Here the ledger
     * has grown by one entry and the line was copied forward unchanged — which is exactly how a tally that is
     * typed rather than computed goes wrong, one paste at a time.
     */
    @Test
    void the_guard_catches_a_count_copied_forward_into_a_longer_ledger() {
        WindowsGapIsDerivedTest.Gap gap = WindowsGapIsDerivedTest.newestGap(ledger(6, RIGHT));
        assertEquals(5, gap.derived(), "six entries, so five since the anchor");
        assertEquals(OptionalInt.of(4), gap.stated());
        assertTrue(gap.derived() != gap.stated().getAsInt(), "and the two disagree, which is the failure");
    }

    /**
     * The historical break, replayed as the new form would have carried it. The real one reset from
     * {@code fourteenth} to {@code eleventh}; the arithmetic equivalent is a line four low, which the old form
     * could not detect because nothing compared it to anything.
     */
    @Test
    void the_guard_catches_the_four_low_reset_that_went_unnoticed_for_eight_entries() {
        WindowsGapIsDerivedTest.Gap gap = WindowsGapIsDerivedTest.newestGap(
                ledger(16, "**Windows is unchanged** — last green `01067c3`, 11 ledger entries ago."));
        assertEquals(15, gap.derived());
        assertEquals(11, gap.stated().getAsInt(), "four low, as the eleventh-after-fourteenth line was");
    }

    /** Dropping the count must not read as compliance — that is how the previous tally stopped being checked. */
    @Test
    void a_line_with_no_count_is_reported_as_stating_none_rather_than_as_agreeing() {
        WindowsGapIsDerivedTest.Gap gap = WindowsGapIsDerivedTest.newestGap(
                ledger(5, "**Windows is unchanged** — last green `01067c3`."));
        assertEquals(OptionalInt.empty(), gap.stated());
        assertEquals(4, gap.derived());
    }

    /** The retired form is not accepted as a count, so reviving it fails both assertions rather than neither. */
    @Test
    void the_retired_word_ordinal_is_not_read_as_a_gap() {
        List<String> lines = ledger(5,
                "**Windows is unchanged** — last green `01067c3`, for the nineteenth entry running.");
        assertEquals(OptionalInt.empty(), WindowsGapIsDerivedTest.newestGap(lines).stated(),
                "a word ordinal is not a derived count and must not satisfy the comparison");
        assertEquals(1, WindowsGapIsDerivedTest.wordOrdinals(lines),
                "and it is counted as the retired form, so the population assertion catches it too");
    }

    // ---- the ways a prose scan silently finds nothing -------------------------------------------------------------

    /**
     * The anchor is a heading phrase, so rewording that heading would leave the gap measured from nothing. This
     * package's standing rule is that a walk which finds nothing must fail rather than pass; for a subtraction
     * the equivalent is refusing to derive 0.
     */
    @Test
    void a_missing_anchor_throws_rather_than_deriving_zero() {
        List<String> lines = List.of(
                "## 2026-10-02 — Windows is green again at last",
                "**Windows is unchanged** — last green `01067c3`, 35 ledger entries ago.");
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> WindowsGapIsDerivedTest.newestGap(lines));
        assertTrue(thrown.getMessage().contains(WindowsGapIsDerivedTest.ANCHOR),
                "and it names the phrase it could not find, so the fix is obvious from the failure");
    }

    /** The newest line is the one checked, not the first — the guard must read forwards, not stop at a match. */
    @Test
    void the_newest_line_is_the_one_compared_and_not_an_earlier_one() {
        List<String> lines = List.of(
                "## 2026-10-02 — " + WindowsGapIsDerivedTest.ANCHOR,
                "**Windows is unchanged** — last green `01067c3`, 0 ledger entries ago.",
                "## 2026-10-03 — a later entry",
                "**Windows is unchanged** — last green `01067c3`, 1 ledger entries ago.");
        assertEquals(1, WindowsGapIsDerivedTest.newestGap(lines).derived());
        assertEquals(OptionalInt.of(1), WindowsGapIsDerivedTest.newestGap(lines).stated());
    }

    // ---- and the case it cannot catch -----------------------------------------------------------------------------

    /**
     * <b>Pinned because it is the guard's real limit.</b> Only the newest line is compared, so a wrong count in an
     * older entry stays wrong forever. That is deliberate — the ledger is append-only and the sixteen drifted
     * lines are kept with their explanation — but it means this guard proves the count is right <em>now</em> and
     * says nothing about the document's history. Anyone reading a middle entry's number is reading an unchecked
     * one.
     */
    @Test
    void a_wrong_count_in_an_older_entry_is_not_caught_and_that_is_the_design() {
        List<String> lines = List.of(
                "## 2026-10-02 — " + WindowsGapIsDerivedTest.ANCHOR,
                "## 2026-10-03 — an entry whose count is nonsense",
                "**Windows is unchanged** — last green `01067c3`, 900 ledger entries ago.",
                "## 2026-10-04 — the newest entry, which is right",
                "**Windows is unchanged** — last green `01067c3`, 2 ledger entries ago.");
        WindowsGapIsDerivedTest.Gap gap = WindowsGapIsDerivedTest.newestGap(lines);
        assertEquals(2, gap.derived());
        assertEquals(OptionalInt.of(2), gap.stated(),
                "the 900 two lines up is untouched by this guard. Append-only is the reason, and the cost is "
                        + "that only the newest number in this document has ever been checked");
    }
}
