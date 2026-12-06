package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeChoice;
import java.util.List;
import java.util.Objects;

/**
 * Backs the Merge Wizard (drill-down {@code vellum-rcp-merge-wizard.md}). Turns a {@link ConflictInbox}'s hard
 * {@link Decision}s into {@link MergeRow}s, lets the user resolve each conflict independently (with Keep-All
 * shortcuts), and produces the {@link InteractiveMergePolicy.MergeChoicePrompt} the SDK {@code Merger} consumes
 * to apply the merge. SWT-free and headless-testable; it drives the real SDK merge machinery unchanged.
 *
 * <p>Per-conflict resolution is what no single headless policy expresses: one merge can keep the local side of
 * one collision and take the incoming side of the next.
 */
public final class MergeSession {

    private final List<MergeRow> rows;
    private final List<String> softWarnings;

    public MergeSession(ConflictInbox inbox) {
        this(inbox, DecisionRenderer.basic());
    }

    public MergeSession(ConflictInbox inbox, DecisionRenderer renderer) {
        Objects.requireNonNull(inbox, "inbox");
        Objects.requireNonNull(renderer, "renderer");
        this.rows = inbox.decisions().stream()
                .map(decision -> new MergeRow(decision, renderer.render(decision)))
                .toList();
        this.softWarnings = List.copyOf(inbox.softWarnings());
    }

    /** The hard-conflict rows to resolve (immutable list; the rows themselves carry mutable choices). */
    public List<MergeRow> rows() {
        return rows;
    }

    /** Non-blocking soft warnings to display alongside the conflicts. */
    public List<String> softWarnings() {
        return softWarnings;
    }

    /** True when there is at least one hard conflict to resolve. */
    public boolean hasConflicts() {
        return !rows.isEmpty();
    }

    public void resolve(MergeRow row, MergeChoice choice) {
        Objects.requireNonNull(row, "row").resolve(choice);
    }

    public void resolve(int index, MergeChoice choice) {
        rows.get(index).resolve(choice);
    }

    /** Keep My changes everywhere (drill-down: Keep-All-Mine). */
    public void keepAllLocal() {
        rows.forEach(row -> row.resolve(MergeChoice.ACCEPT_LOCAL));
    }

    /** Keep Their changes everywhere (drill-down: Keep-All-Theirs). */
    public void keepAllIncoming() {
        rows.forEach(row -> row.resolve(MergeChoice.ACCEPT_INCOMING));
    }

    public int unresolvedCount() {
        return (int) rows.stream().filter(row -> !row.isResolved()).count();
    }

    /** True once every conflict has a choice, so the merge can be applied. */
    public boolean isComplete() {
        return rows.stream().allMatch(MergeRow::isResolved);
    }

    /**
     * The prompt the SDK {@code Merger} calls per decision (via {@link InteractiveMergePolicy}). Returns the
     * user's recorded choice for a decision, or {@code null} to abort — so applying an incomplete session leaves
     * the workspace untouched.
     *
     * <p>Marked {@linkplain InteractiveMergePolicy#askingAPerson as asking a person}, because every choice in a
     * session is one a person made — a bulk shortcut included, since a person pressed it with the decisions in
     * front of them. That mark is what lets the {@code Merger} accept this prompt's answer to a conflict on the
     * project's own settings, which no rule may settle (docs/design/reserved-settings-model.md).
     */
    public InteractiveMergePolicy.MergeChoicePrompt prompt() {
        return InteractiveMergePolicy.askingAPerson(decision -> {
            for (MergeRow row : rows) {
                if (row.decision().equals(decision)) {
                    return row.choice().orElse(null);
                }
            }
            return null; // unknown decision → abort rather than guess
        });
    }
}
