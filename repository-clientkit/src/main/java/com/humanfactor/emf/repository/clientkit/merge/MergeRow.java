package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.merge.MergeChoice;
import java.util.Objects;
import java.util.Optional;

/**
 * One row of the Merge Wizard (drill-down {@code vellum-rcp-merge-wizard.md}): a hard-conflict {@link Decision}
 * with its rendered "yours vs incoming" description and the user's {@link MergeChoice}. Unresolved until the user
 * (or a Keep-All shortcut) picks a side; the {@link MergeSession} drives resolution.
 */
public final class MergeRow {

    private final Decision decision;
    private final String description;
    private MergeChoice choice; // null until resolved

    MergeRow(Decision decision, String description) {
        this.decision = Objects.requireNonNull(decision, "decision");
        this.description = Objects.requireNonNull(description, "description");
    }

    public Decision decision() {
        return decision;
    }

    public String description() {
        return description;
    }

    public Optional<MergeChoice> choice() {
        return Optional.ofNullable(choice);
    }

    public boolean isResolved() {
        return choice != null;
    }

    void resolve(MergeChoice choice) {
        this.choice = Objects.requireNonNull(choice, "choice");
    }
}
