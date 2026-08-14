package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeChoice;
import java.util.Optional;

/**
 * The per-project rule for resolving a hard merge conflict (ADR&nbsp;0006, Phase&nbsp;4). When an update or an
 * offline-drain re-commit collides with another client's change, this policy decides whether the workbench asks the
 * user or resolves the collision headlessly by always keeping one side.
 *
 * <p>Each non-{@link #ASK} policy is expressible as a single {@link MergeChoice} applied to <em>every</em> decision,
 * so it drops straight into the SDK {@code Merger} through an {@link InteractiveMergePolicy} — the same seam the Merge
 * Wizard uses, only answered by a rule instead of a person. {@link #ASK} carries no automatic answer: it means "open
 * the Merge Wizard", the safe default.
 *
 * <p><b>Last-write-wins is a side-preference, not a clock.</b> True clock-based LWW needs per-operation authorship and
 * timestamps the model does not yet carry (ADR&nbsp;0006 §risks), so {@link #LAST_WRITE_WINS} ships as an honest
 * partial: it prefers the <em>local</em> side, because the reconnecting client's queued edit is the write being
 * replayed now. Modelling it as its own policy (rather than an alias of {@link #KEEP_MINE}) keeps the wiring stable
 * for the day a real timestamped resolver slots in behind the same name.
 */
public enum ConflictPolicy {

    /** Open the Merge Wizard and let the user resolve each conflict. The default — never silently discards a side. */
    ASK,

    /** Keep the local (my) side of every conflict; drop the conflicting incoming operations. */
    KEEP_MINE,

    /** Keep the incoming (their) side of every conflict; drop the conflicting local operations. */
    KEEP_THEIRS,

    /** Last-write-wins by side-preference: keep the local side (the write being replayed now). See the type note. */
    LAST_WRITE_WINS;

    /** True when this policy resolves conflicts without a user interface (everything but {@link #ASK}). */
    public boolean isAutomatic() {
        return this != ASK;
    }

    /** The single {@link MergeChoice} this policy applies to every decision, or empty for {@link #ASK}. */
    public Optional<MergeChoice> automaticChoice() {
        return switch (this) {
            case ASK -> Optional.empty();
            case KEEP_THEIRS -> Optional.of(MergeChoice.ACCEPT_INCOMING);
            case KEEP_MINE, LAST_WRITE_WINS -> Optional.of(MergeChoice.ACCEPT_LOCAL);
        };
    }

    /**
     * A {@link InteractiveMergePolicy.MergeChoicePrompt} that answers every decision with this policy's fixed choice,
     * or empty for {@link #ASK}. This is what {@code SyncGateway.resolveWith(...)} consumes to apply the merge
     * headlessly — the same prompt shape a {@code MergeSession} produces from the user's clicks.
     */
    public Optional<InteractiveMergePolicy.MergeChoicePrompt> automaticPrompt() {
        return automaticChoice().map(choice -> decision -> choice);
    }

    /** A short human-readable label for a menu or a properties combo. */
    public String label() {
        return switch (this) {
            case ASK -> "Ask me";
            case KEEP_MINE -> "Keep mine";
            case KEEP_THEIRS -> "Keep theirs";
            case LAST_WRITE_WINS -> "Last write wins";
        };
    }
}
