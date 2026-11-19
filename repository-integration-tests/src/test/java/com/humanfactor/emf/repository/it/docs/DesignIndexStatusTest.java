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
 * <b>Every design-index entry states its note's status in one slot, and the slot does not contradict the note.</b>
 *
 * <h2>Why this exists</h2>
 * A note's status is stated twice, once in its own {@code Status:} line and once in the index entry that summarises
 * it, and the two drift. {@code AdrIndexTest} holds the ADR index to its records; nothing held the design index to
 * its notes, and the same defect was found by reading four times before this class existed. Its first version, which
 * read the index's free prose, then found five more in its first afternoon, every one an index entry saying
 * <i>not built</i> or <i>proposal</i> over a note saying built. Each time the note's status line had moved and its
 * index entry had not.
 *
 * <h2>The slot</h2>
 * So the index now states status in one place, the way the ADR index has a column: a parenthetical straight after the
 * entry's italic title, or straight after the dash when an entry has none, whose first element is one bold word from
 * {@link #VOCABULARY} — {@code (**built**)}, {@code (**partly built** — tier A only)}. Detail follows the dash. The
 * first test requires it on every entry, so a new entry cannot leave its status implied.
 *
 * <h2>What is compared, and why so little</h2>
 * The note's side is still prose. So the comparison reduces both sides to one fact, <b>does the thing exist</b>, and
 * fails only when one says {@link State#BUILT} and the other {@link State#NOT_BUILT}. <i>Partly built</i> reads as
 * built, because the question a status answers first is whether there is anything to use. <i>Reference</i>, for a
 * document that is not about building anything, compares with nothing. A note with no {@code Status:} line has only
 * its slot, which this class can require but not check.
 */
@Tag("docs")
class DesignIndexStatusTest {

    enum State { BUILT, NOT_BUILT, UNKNOWN }

    /** The words a slot may carry, and what each says about whether the thing exists. */
    static final List<String> VOCABULARY = List.of("built", "partly built", "not built", "reference");

    private static final Path INDEX = Path.of("docs/design/README.md");

    /** The index's rendered twin, whose badges restate the slots by hand. */
    private static final Path TWIN = Path.of("docs/design/rendered/design-notes-index.html");

    /** A twin card's source note, and the badge beside it if it has one. */
    private static final Pattern TWIN_CARD = Pattern.compile(
            "<span class=\"src\">([^<]+)</span>\\s*(?:<span class=\"v (\\w+)\">([^<]*)</span>)?");

    /** An index entry: the linked note, then its summary, up to the next entry or heading. */
    private static final Pattern ENTRY =
            Pattern.compile("(?m)^- \\*\\*\\[[^\\]]+\\.md]\\(([^)]+\\.md)\\)\\*\\*(.*(?:\\n  .*)*)");

    /** The slot: after the dash, an optional italic title, then {@code (**word**}. */
    private static final Pattern SLOT = Pattern.compile(
            "^\\s*[—-]\\s*(?:\\*[^*]+\\*\\s*)?\\(\\*\\*(built|partly built|not built|reference)\\*\\*");

    /**
     * A note's status line, in each shape this tree writes: {@code **Status:** x}, {@code - **Status:** x},
     * {@code **Status: x.**}, and the specification's {@code Status: **x**}. The first version read only the first
     * two and skipped two notes that spell it the third way.
     */
    private static final Pattern STATUS_LINE = Pattern.compile("(?i)^[\\s>*-]*\\**status:\\**:?\\s*(.+)");

    /** "proposal" unless negated: "Guidance, not a design proposal" is a note saying it is not one. */
    private static final Pattern NEGATIVE = Pattern.compile(
            "(?i)\\b(not (yet )?built|nothing (is )?built|unbuilt|not implemented|proposed|\\(not built\\))"
                    + "|(?<!\\bnot a design )(?<!\\bnot a )\\bproposal\\b");

    /** "built" not negated, or one of its synonyms. "since built" and "then built" are the positive case. */
    private static final Pattern POSITIVE = Pattern.compile(
            "(?i)(?<!\\bnot )(?<!\\bnothing )(?<!\\bnothing is )(?<!\\bnot yet )(?<!\\bun)\\bbuilt\\b|\\bas-built\\b"
                    + "|\\bimplemented\\b|\\bshipped\\b|\\blanded\\b");

    /** Far below the real figures; guard a parse that matched nothing, which would agree with any index. */
    private static final int FEWEST_PLAUSIBLE_ENTRIES = 60;
    private static final int FEWEST_PLAUSIBLE_PAIRS = 25;
    private static final int FEWEST_PLAUSIBLE_BADGES = 15;

    @Test
    void everyEntryStatesItsStatusInTheSlot() throws IOException {
        List<String> entries = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        Matcher entry = ENTRY.matcher(index());
        while (entry.find()) {
            entries.add(entry.group(1));
            if (slot(entry.group(2)).isEmpty()) {
                missing.add(entry.group(1));
            }
        }
        assertTrue(entries.size() >= FEWEST_PLAUSIBLE_ENTRIES,
                "found only " + entries.size() + " index entries, under the floor of " + FEWEST_PLAUSIBLE_ENTRIES
                        + "; the entry pattern stopped matching the index's shape");
        assertEquals(List.of(), missing,
                "these " + INDEX + " entries do not state a status. Put one straight after the italic title, or "
                        + "after the dash when there is none, as a parenthetical whose first element is one bold word "
                        + "from " + VOCABULARY + ", e.g. (**built**) or (**partly built** — tier A only). The word "
                        + "is what the note's own Status: line would say; for a note with none, read the note.");
    }

    @Test
    void theSlotDoesNotContradictTheNotesOwnStatus() throws IOException {
        Path root = repoRoot();
        Matcher entry = ENTRY.matcher(index());
        List<String> contradictions = new ArrayList<>();
        int compared = 0;
        while (entry.find()) {
            Path note = root.resolve(INDEX).getParent().resolve(entry.group(1)).normalize();
            Optional<String> slot = slot(entry.group(2));
            if (!Files.isRegularFile(note) || slot.isEmpty()) {
                continue;
            }
            Optional<String> lead = statusLead(Files.readString(note, StandardCharsets.UTF_8));
            State listed = stateOfSlot(slot.get());
            State said = lead.map(DesignIndexStatusTest::classify).orElse(State.UNKNOWN);
            if (listed == State.UNKNOWN || said == State.UNKNOWN) {
                continue;
            }
            compared++;
            if (said != listed) {
                contradictions.add(entry.group(1) + ": the index slot says \"" + slot.get() + "\", the note says \""
                        + lead.get().replace("*", "").strip() + "\"");
            }
        }
        assertTrue(compared >= FEWEST_PLAUSIBLE_PAIRS,
                "compared only " + compared + " slots with their notes, under the floor of " + FEWEST_PLAUSIBLE_PAIRS
                        + ". The slot or the status parse stopped matching, and a check that compares nothing agrees "
                        + "with any index");
        assertEquals(List.of(), contradictions,
                INDEX + " contradicts the notes it indexes about whether their subject is built. The note's status "
                        + "line is authoritative: fix the slot, or the note if the note is what went stale. The rendered "
                        + "twin of the index may carry the same claim as a badge (rendered/rendered.lock).\n  "
                        + String.join("\n  ", contradictions));
    }

    /**
     * <b>The rendered twin's badges say what the slots say.</b>
     *
     * <p>The twin restates the index as a page, and some of its cards carry a status badge typed by hand. Nothing
     * read them, and they were the worst-kept statement of status in the tree: of 22 badges, eight were wrong, every
     * one claiming built for a note that was not, or was a proposal, or was a guide. Its lock
     * ({@code rendered/rendered.lock}) records that someone read the page against the index's diff, which is a claim
     * about a reading and not about a badge.
     *
     * <p>A badge is optional; one that is there must carry the slot's word exactly, in the style that word takes
     * ({@code v built} for built, the caution style {@code v prop} for partly built and not built), and a note whose
     * slot says <i>reference</i> carries none, because reference says nothing about building. A card whose source
     * is not an index entry (the twin also links an ADR directory) is not compared.
     */
    @Test
    void theTwinsBadgesSayWhatTheSlotsSay() throws IOException {
        java.util.Map<String, String> slots = new java.util.HashMap<>();
        Matcher entry = ENTRY.matcher(index());
        while (entry.find()) {
            slot(entry.group(2)).ifPresent(word -> slots.put(fileName(entry.group(1)), word));
        }
        String twin = Files.readString(repoRoot().resolve(TWIN), StandardCharsets.UTF_8);
        Matcher card = TWIN_CARD.matcher(twin);
        List<String> wrong = new ArrayList<>();
        int badges = 0;
        while (card.find()) {
            String note = fileName(card.group(1));
            String word = slots.get(note);
            if (word == null || card.group(2) == null) {
                continue;
            }
            badges++;
            String style = card.group(2);
            String text = card.group(3).strip();
            String wantedStyle = word.equals("built") ? "built" : "prop";
            if (word.equals("reference")) {
                wrong.add(note + ": badge \"" + text + "\" on a note whose slot is reference; remove it");
            } else if (!text.equals(word) || !style.equals(wantedStyle)) {
                wrong.add(note + ": badge \"" + text + "\" (v " + style + "), slot \"" + word + "\" (wants v "
                        + wantedStyle + ")");
            }
        }
        assertTrue(badges >= FEWEST_PLAUSIBLE_BADGES,
                "read only " + badges + " badges from " + TWIN + ", under the floor of " + FEWEST_PLAUSIBLE_BADGES
                        + "; the card pattern stopped matching the page");
        assertEquals(List.of(), wrong,
                TWIN + " badges disagree with the index slots they restate. The slot is authoritative here, being "
                        + "the checked one: correct the badge, then re-lock the twin's row in rendered/rendered.lock "
                        + "after reading the page against the index.\n  " + String.join("\n  ", wrong));
    }

    /**
     * <b>The twin has a card for every index entry.</b>
     *
     * <p>It had 81 cards for 90 entries, and which were missing was not something anyone could see from either page:
     * five of the eight notes in <i>Keeping these notes honest</i>, the section that says how this repository checks
     * itself, were among them, so a reader of the page got almost none of it. The badges above are checked only where
     * a card exists, which made the omission invisible to that check too.
     *
     * <p>{@link #NOT_IN_THE_TWIN} is where a deliberate omission goes, with its reason. It is empty: none of the ten
     * missing cards had been left out on purpose.
     */
    @Test
    void theTwinHasACardForEveryIndexEntry() throws IOException {
        List<String> entries = new ArrayList<>();
        Matcher entry = ENTRY.matcher(index());
        while (entry.find()) {
            entries.add(fileName(entry.group(1)));
        }
        java.util.Set<String> cards = new java.util.HashSet<>();
        Matcher card = TWIN_CARD.matcher(Files.readString(repoRoot().resolve(TWIN), StandardCharsets.UTF_8));
        while (card.find()) {
            cards.add(fileName(card.group(1)));
        }
        List<String> missing = entries.stream()
                .filter(note -> !cards.contains(note) && !NOT_IN_THE_TWIN.containsKey(note)).toList();
        List<String> staleExclusions = NOT_IN_THE_TWIN.keySet().stream()
                .filter(note -> cards.contains(note) || !entries.contains(note)).sorted().toList();
        assertTrue(entries.size() >= FEWEST_PLAUSIBLE_ENTRIES && cards.size() >= FEWEST_PLAUSIBLE_ENTRIES,
                "read " + entries.size() + " index entries and " + cards.size() + " twin cards; one of the two "
                        + "patterns stopped matching");
        assertEquals(List.of(), missing,
                TWIN + " has no card for these " + INDEX + " entries. Add one in the section the index puts the "
                        + "entry in, with the badge its slot calls for (none for reference), then re-lock the twin; or, "
                        + "if leaving it out is deliberate, add it to NOT_IN_THE_TWIN with the reason.");
        assertEquals(List.of(), staleExclusions,
                "NOT_IN_THE_TWIN names notes that now have a card, or that the index no longer lists: remove them");
    }

    /** Index entries deliberately left off the twin, each with the reason. None, at the commit that added this. */
    private static final java.util.Map<String, String> NOT_IN_THE_TWIN = java.util.Map.of();

    private static String fileName(String path) {
        return Path.of(path).getFileName().toString();
    }

    /** The classifier on the status lines this tree actually writes, both ways, so it cannot pass by recognising nothing. */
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

    /** The slot and the status line, on every shape this tree writes them in. */
    @Test
    void theSlotAndTheStatusLineAreReadWhereverTheyAre() {
        assertEquals(Optional.of("built"), slot(" — *Detecting model drift* (**built** — options B and C)."));
        assertEquals(Optional.of("not built"), slot(" — *The config schema fallback.* (**not built**) The remedy"));
        assertEquals(Optional.of("partly built"), slot(" — (**partly built**) real-time pub/sub for version events"));
        assertEquals(Optional.empty(), slot(" — *A seam* (proposal). Whether it is built"));
        assertEquals(Optional.empty(), slot(" — *A seam.* The prose says (**built**) later, not in the slot."));

        assertEquals(Optional.of("built."), statusLead("# T\n\n**Status: built.** This began as a scope\n"));
        assertEquals(Optional.of("**Built."), statusLead("# T\n\n- **Status:** **Built.** The lifter is\n"));
        assertEquals(Optional.of("**Built** — all 17 sections"),
                statusLead("# T\n\nStatus: **Built** — all 17 sections · Audience: x\n"));
        assertEquals(Optional.empty(), statusLead("# T\n\nThis note has no status line.\n"));
    }

    static State stateOfSlot(String word) {
        return switch (word) {
            case "built", "partly built" -> State.BUILT;
            case "not built" -> State.NOT_BUILT;
            default -> State.UNKNOWN;
        };
    }

    /** NOT_BUILT only when nothing in the phrase says built; a phrase saying both says some of it exists. */
    static State classify(String phrase) {
        String text = phrase.replace("*", "");
        if (POSITIVE.matcher(text).find()) {
            return State.BUILT;
        }
        return NEGATIVE.matcher(text).find() ? State.NOT_BUILT : State.UNKNOWN;
    }

    /** The slot's word, if the entry has a slot. */
    static Optional<String> slot(String summary) {
        Matcher slot = SLOT.matcher(summary.replaceAll("\\s+", " "));
        return slot.find() ? Optional.of(slot.group(1)) : Optional.empty();
    }

    /** The lead of a note's status line, from its first forty lines: up to a sentence break or {@code ·}. */
    static Optional<String> statusLead(String note) {
        String[] lines = note.split("\n", 41);
        for (int i = 0; i < Math.min(lines.length, 40); i++) {
            Matcher status = STATUS_LINE.matcher(lines[i]);
            if (status.find()) {
                String lead = status.group(1).split(" · ", 2)[0];
                Matcher sentence = Pattern.compile("^(.*?[.!?])(\\*\\*)?\\s").matcher(lead + " ");
                return Optional.of(sentence.find() ? sentence.group(1) : lead.strip());
            }
        }
        return Optional.empty();
    }

    private static String index() throws IOException {
        return Files.readString(repoRoot().resolve(INDEX), StandardCharsets.UTF_8);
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
