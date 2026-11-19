package com.humanfactor.emf.repository.it.docs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * <b>The design-note index does not say a note's subject is built when the note says it is not, or the reverse.</b>
 *
 * <h2>Why this exists</h2>
 * A note's status is stated twice, once in its own {@code **Status:**} line and once in the index entry that
 * summarises it, and the two drift. {@code AdrIndexTest} holds the ADR index to its records; nothing held the
 * design index to its notes, and the same defect was found by reading four times: ADR 0019's headline, ADR 0011's
 * row, {@code vellum-sdk.md}'s status line, and the index calling
 * {@code projection-cache-reference-implementations.md} <i>proposed</i> with all seven of its options shipped. This
 * check's first run found two more, both in the same direction: the index called {@code rubric-emf-fidelity.md}
 * <i>"analysis, not built"</i> and {@code dangling-references.md} <i>"an assessment, nothing built"</i>, and both
 * notes said built.
 *
 * <h2>What it compares, and why so little</h2>
 * The ADR index has a status column; the design index has prose. So this does not compare wording. It reduces
 * each side to one fact, <b>does the thing exist</b>, and fails only when one side says {@link State#BUILT} and the
 * other {@link State#NOT_BUILT}. Everything else is {@link State#UNKNOWN} and never fails. {@code AdrIndexTest}
 * compares lead words for the same reason: the fact a reader scans for, not the detail beside it.
 * <ul>
 *   <li><b>The note's side</b> is the lead of its {@code Status:} line, up to the first sentence break or
 *       {@code ·}. A note with no status line has nothing to compare.</li>
 *   <li><b>The index's side</b> is the entry's first emphasised phrase, bold or italic, that says built or not
 *       built. Emphasis rather than any mention, because an entry legitimately describes parts: a note that is
 *       built can still name "a designed-but-unbuilt path" in passing, and that is not the entry's status.</li>
 * </ul>
 *
 * <h2>The direction a reader is hurt by is both</h2>
 * An index that says <i>not built</i> over a built note sends someone to build it again; one that says
 * <i>built</i> over a design sends someone looking for code that does not exist. Partly built against built is
 * tolerated, for the lead-word reason above: the question a status answers first is whether there is anything to
 * use.
 */
@Tag("docs")
class DesignIndexStatusTest {

    enum State { BUILT, NOT_BUILT, UNKNOWN }

    private static final Path INDEX = Path.of("docs/design/README.md");

    /** An index entry: the linked note, then its summary, up to the next entry or heading. */
    private static final Pattern ENTRY = Pattern.compile("(?m)^- \\*\\*\\[[^\\]]+\\.md]\\(([^)]+\\.md)\\)\\*\\*(.*(?:\\n  .*)*)");

    /** Bold or italic spans in an entry's summary, in order. */
    private static final Pattern EMPHASIS = Pattern.compile("\\*\\*([^*]+)\\*\\*|(?<!\\*)\\*([^*\\s][^*]*)\\*(?!\\*)");

    /** A note's status line: {@code **Status:**}, {@code - **Status:**}, {@code > **Status:**}. */
    private static final Pattern STATUS_LINE = Pattern.compile("(?i)\\*\\*status:?\\*\\*:?\\s*(.+)");

    /** "proposal" unless negated: "Guidance, not a design proposal" is a note saying it is not one. */
    private static final Pattern NEGATIVE = Pattern.compile(
            "(?i)\\b(not (yet )?built|nothing (is )?built|unbuilt|not implemented|proposed|\\(not built\\))"
                    + "|(?<!\\bnot a design )(?<!\\bnot a )\\bproposal\\b");

    /**
     * The index's de facto status slot: a parenthetical straight after the italic title, as in
     * {@code *Title* (**analysis, not built**)} or {@code *Title* (proposal)}. Read before any emphasis, because the
     * first version read emphasis only and passed an entry whose whole status was a plain {@code (proposal)}.
     */
    private static final Pattern STATUS_SLOT = Pattern.compile("^\\s*[—-]\\s*\\*[^*]+\\*\\s*\\(((?:[^()]|\\([^()]*\\))*)\\)");

    /** "built" not negated, or one of its synonyms. "since built" and "then built" are the positive case. */
    private static final Pattern POSITIVE = Pattern.compile(
            "(?i)(?<!\\bnot )(?<!\\bnothing )(?<!\\bnothing is )(?<!\\bnot yet )(?<!\\bun)\\bbuilt\\b|\\bas-built\\b|\\bimplemented\\b"
                    + "|\\bshipped\\b|\\blanded\\b");

    /** Far below the real figure; guards a parse that compared nothing, which would agree with any index. */
    private static final int FEWEST_PLAUSIBLE_PAIRS = 8;

    @Test
    void theIndexDoesNotContradictANotesOwnStatus() throws IOException {
        Path root = repoRoot();
        String index = Files.readString(root.resolve(INDEX), StandardCharsets.UTF_8);
        Matcher entry = ENTRY.matcher(index);
        List<String> contradictions = new ArrayList<>();
        int compared = 0;
        while (entry.find()) {
            Path note = root.resolve(INDEX).getParent().resolve(entry.group(1)).normalize();
            if (!Files.isRegularFile(note)) {
                continue;
            }
            Optional<String> noteStatus = statusLead(Files.readString(note, StandardCharsets.UTF_8));
            Optional<String> indexStatus = indexClaim(entry.group(2));
            if (noteStatus.isEmpty() || indexStatus.isEmpty()) {
                continue;
            }
            State said = classify(noteStatus.get());
            State listed = classify(indexStatus.get());
            if (said == State.UNKNOWN || listed == State.UNKNOWN) {
                continue;
            }
            compared++;
            if (said != listed) {
                contradictions.add(entry.group(1) + ": the index says \"" + indexStatus.get().replace("*", "").strip()
                        + "\" (" + listed + "), the note says \"" + noteStatus.get().replace("*", "").strip()
                        + "\" (" + said + ")");
            }
        }
        assertTrue(compared >= FEWEST_PLAUSIBLE_PAIRS,
                "compared only " + compared + " index entries with their notes, under the floor of "
                        + FEWEST_PLAUSIBLE_PAIRS + ". The entry or status parse stopped matching, and a check that "
                        + "compares nothing agrees with any index");
        assertEquals(List.of(), contradictions,
                INDEX + " contradicts the notes it indexes about whether their subject is built. The note's status "
                        + "line is authoritative: fix the index entry, or the note if the note is what went stale. A "
                        + "rendered twin of the index may need the same correction (rendered/rendered.lock).\n  "
                        + String.join("\n  ", contradictions));
    }

    /**
     * The classifier on known phrasings, both ways. Without this a classifier that recognised nothing would make the
     * check above pass on every index, and the floor alone would only say so after the real data changed.
     */
    @Test
    void theClassifierReadsTheStatusesThisTreeActuallyWrites() {
        for (String built : List.of("**Built.** This note was written as analysis", "built, phases 1–6.",
                "assessment, then a decision, then built.", "sketch, since built.", "spec, since built — twice.",
                "as-built (traces the shipped code)", "Implemented — living status doc.", "§6 steps 1–5 built",
                "partly built — the client edge shipped")) {
            assertEquals(State.BUILT, classify(built), built);
        }
        for (String notBuilt : List.of("analysis, not built", "An assessment, nothing built.", "proposal",
                "not built — a design, and deliberately a small one.", "sketch / proposal (not built)", "proposed.",
                "A design, not built.")) {
            assertEquals(State.NOT_BUILT, classify(notBuilt), notBuilt);
        }
        for (String unknown : List.of("Guidance, not a design proposal", "live", "derived from the benchmark suite",
                "Building a Tier A client.")) {
            assertEquals(State.UNKNOWN, classify(unknown), unknown);
        }
    }

    /** Where the index states a status, on the shapes this index uses. */
    @Test
    void theIndexClaimIsReadFromItsStatusSlotFirst() {
        assertEquals(Optional.of("proposal"), indexClaim(" — *A seam* (proposal). Whether **it is built** matters."));
        assertEquals(Optional.of("**analysis, not built**"), indexClaim(" — *Fidelity* (**analysis, not built**). Text."));
        assertEquals(Optional.of("A design, not built."), indexClaim(" — *Diagrams.* **A design, not built.** What a"));
        assertEquals(Optional.empty(), indexClaim(" — *Model evolution.* The designed-but-unbuilt path, in prose."));
    }

    /** NOT_BUILT only when nothing in the phrase says built; a phrase saying both says some of it exists. */
    static State classify(String phrase) {
        String text = phrase.replace("*", "");
        if (POSITIVE.matcher(text).find()) {
            return State.BUILT;
        }
        return NEGATIVE.matcher(text).find() ? State.NOT_BUILT : State.UNKNOWN;
    }

    /** The lead of a note's status line, from its first forty lines: up to a sentence break or {@code ·}. */
    static Optional<String> statusLead(String note) {
        String[] lines = note.split("\n", 41);
        for (int i = 0; i < Math.min(lines.length, 40); i++) {
            Matcher status = STATUS_LINE.matcher(lines[i]);
            if (status.find()) {
                String lead = status.group(1).split(" · ", 2)[0];
                Matcher sentence = Pattern.compile("^(.*?[.!?])(\\*\\*)?\\s").matcher(lead + " ");
                return Optional.of(sentence.find() ? sentence.group(1) : lead);
            }
        }
        return Optional.empty();
    }

    /**
     * What the index entry says about built or not built: its status slot if that says either, else its first
     * emphasised phrase that does, else nothing.
     */
    static Optional<String> indexClaim(String summary) {
        String flat = summary.replaceAll("\\s+", " ");
        Matcher slot = STATUS_SLOT.matcher(flat);
        if (slot.find() && classify(slot.group(1)) != State.UNKNOWN) {
            return Optional.of(slot.group(1));
        }
        Matcher span = EMPHASIS.matcher(flat);
        while (span.find()) {
            String text = span.group(1) != null ? span.group(1) : span.group(2);
            if (classify(text) != State.UNKNOWN) {
                return Optional.of(text);
            }
        }
        return Optional.empty();
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve(INDEX))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("cannot locate the repository root from " + Path.of("").toAbsolutePath());
        }
        return dir;
    }
}
