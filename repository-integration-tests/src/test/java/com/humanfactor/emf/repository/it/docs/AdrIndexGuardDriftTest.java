package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The self-test that gives {@link AdrIndexTest}'s two new comparisons their authority.</b> They are checks over
 * prose, and prose checks fail in one characteristic way: they pass on everything, including the drift they were
 * written for, because a phrase moved or a separator differs. Replaying the actual historical rows is the only thing
 * that distinguishes a working comparison from a regex that matches nothing.
 *
 * <p>Three of the four rows that drifted on this branch are replayed below, in the wording they actually carried.
 * The fourth is here too — as the case neither comparison catches, which is the more useful thing to pin.
 *
 * <p>Deliberately carries no {@code docs} tag and names no document path: it reads nothing from disk, so it belongs
 * in the ordinary module pass rather than the tagged one.
 */
class AdrIndexGuardDriftTest {

    // ---- the open-work comparison ---------------------------------------------------------------------------------

    /** ADR 0006, as the index carried it after the speculative-shadow transport and its display had both shipped. */
    @Test
    void the_guard_catches_a_row_advertising_a_transport_that_had_shipped() {
        List<String> only = AdrIndexTest.openWorkClaimedOnlyByTheIndex(
                "Accepted — implemented (all six roadmap phases; only the speculative-shadow transport remains open)",
                "**Accepted — implemented.** All six roadmap phases below have shipped; the roadmap is kept as the "
                        + "record of how it was built.");
        assertEquals(List.of("remains open"), only,
                "the row promised open work the record had retired, and 'Accepted' matched on both sides");
    }

    /** ADR 0014, as the index carried it after all three phase 6 follow-ons were built. */
    @Test
    void the_guard_catches_a_row_that_still_says_pending() {
        assertEquals(List.of("pending"), AdrIndexTest.openWorkClaimedOnlyByTheIndex(
                "Accepted — implemented (share+checkout family-neutral); follow-on features pending",
                "Accepted — implemented, all phases. Share and checkout are fully content-type-driven."));
    }

    /**
     * The direction that must stay quiet: a record naming work its one-line summary does not is the arrangement
     * {@code AdrIndexTest}'s lead-word rationale argues for, not a defect.
     */
    @Test
    void a_record_that_names_more_outstanding_work_than_the_row_is_not_a_drift() {
        assertEquals(List.of(), AdrIndexTest.openWorkClaimedOnlyByTheIndex(
                "Accepted — all four phases built",
                "Accepted — all four phases built, with one staleness form deliberately not covered and a run "
                        + "against the real metamodel still owed."));
    }

    /**
     * And the reason the markers are phrases. A bare {@code remain} appears in ordinary prose on both sides of this
     * index — "the divergences that remain by design" — and matching it would redden a row that says nothing wrong.
     */
    @Test
    void ordinary_prose_containing_remain_is_not_a_claim_of_open_work() {
        assertEquals(List.of(), AdrIndexTest.openWorkClaimedOnlyByTheIndex(
                "Accepted — all six steps implemented. The checklist records the divergences that remain by design",
                "Accepted — all six steps implemented."));
    }

    /** A phrase the record wraps across a line must still count as said: the status is joined before comparison. */
    @Test
    void a_marker_split_across_a_wrapped_line_in_the_record_still_counts() {
        assertEquals(List.of(), AdrIndexTest.openWorkClaimedOnlyByTheIndex(
                "Accepted — phase 7's verification half closed, the embedder's own figure still owed",
                "Accepted — phases 1, 2, 3 built. Phase 7's end-to-end verification is closed for the mechanism "
                        + "and still\n  owed for the embedder's figure."));
    }

    // ---- the phase-number comparison ------------------------------------------------------------------------------

    /** ADR 0017, as the index carried it while the record had 10 and 11 as well. */
    @Test
    void the_guard_catches_a_row_a_phase_behind_its_record() {
        Set<Integer> row = AdrIndexTest.phaseNumbers("Accepted — phases 1, 2, 3, 5, 6, 7, 8, 9 built; phase 4 dropped");
        Set<Integer> record = AdrIndexTest.phaseNumbers(
                "**Accepted — phases 1, 2, 3, 5, 6, 7, 8, 9, 10 and 11 built**; phase 4 deliberately dropped.");

        assertEquals(Set.of(1, 2, 3, 4, 5, 6, 7, 8, 9), row);
        assertEquals(Set.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11), record);
        assertFalse(row.containsAll(record), "10 and 11 are in the record and not the row — that is the drift");
    }

    /** Ranges are expanded, so a row saying {@code phases 0–5} is not reported as missing 1 through 4. */
    @Test
    void a_range_in_either_place_expands_rather_than_reading_as_two_numbers() {
        assertEquals(Set.of(0, 1, 2, 3, 4, 5), AdrIndexTest.phaseNumbers("implemented (phases 0–5; the engine green)"));
        assertEquals(Set.of(1, 2, 3), AdrIndexTest.phaseNumbers("Accepted — implemented (Phases 1-3)"));
        assertTrue(AdrIndexTest.phaseNumbers("implemented (phases 0–5)")
                        .containsAll(AdrIndexTest.phaseNumbers("phases 0–1 shipped, then phase 5's packaging")),
                "an itemising record under a summarising row must not read as a drift");
    }

    /** A row that summarises in words enumerates nothing, so the comparison stays dormant rather than guessing. */
    @Test
    void a_row_that_does_not_itemise_is_not_forced_to() {
        assertEquals(Set.of(), AdrIndexTest.phaseNumbers("Accepted — all four phases built"));
        assertEquals(Set.of(), AdrIndexTest.phaseNumbers("Accepted — implemented, all phases"));
        assertEquals(Set.of(), AdrIndexTest.phaseNumbers("Accepted (implemented)"));
    }

    /** The extractor must not mistake a section reference for a phase — statuses are full of them. */
    @Test
    void section_references_are_not_phase_numbers() {
        assertEquals(Set.of(7), AdrIndexTest.phaseNumbers("§9 records what changed; §5.4 is the bound; phase 7 is three pieces"));
    }

    // ---- the case neither comparison catches ----------------------------------------------------------------------

    /**
     * <b>ADR 0016's drift is not detectable by comparing the two files, and that is worth a test rather than a
     * footnote.</b> The row said "steps 1–5 implemented, step 6 written" and so did the record's own leading clause;
     * only the record's <em>later</em> sentences said all six steps and the FO-0–FO-3 follow-ons had landed. The two
     * surfaces agreed, and both were behind the code.
     *
     * <p>So a cross-file check has a ceiling: it catches a summary that contradicts its record, never a record that
     * contradicts itself. Closing that would mean comparing a status against the tree, which is a different and much
     * larger instrument. Pinned here so the next reader does not take a green from the two checks above as evidence
     * that no status is stale.
     */
    @Test
    void two_surfaces_that_went_stale_together_are_beyond_this_instrument() {
        String row = "Accepted — steps 1–5 implemented, step 6 written";
        String record = "**Accepted — steps 1–5 implemented**, step 6 (the parity checklist) written. "
                + "All six phasing steps landed. Beyond them, the parity-note follow-ons FO-0/FO-1/FO-2 are now "
                + "built, and FO-3 is now built too, so every parity-checklist row is green.";

        assertEquals(List.of(), AdrIndexTest.openWorkClaimedOnlyByTheIndex(row, record),
                "neither surface claims open work the other does not — they agreed with each other");
        assertTrue(AdrIndexTest.phaseNumbers(row).containsAll(AdrIndexTest.phaseNumbers(record)),
                "and they enumerate the same steps, because the record's lead clause was stale in the same way");
    }
}
