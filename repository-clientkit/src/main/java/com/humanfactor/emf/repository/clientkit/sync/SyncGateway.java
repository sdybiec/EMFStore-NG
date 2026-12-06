package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.PendingUpdate;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;

/**
 * The synchronization seam behind the commit/update view-models (drill-down
 * {@code vellum-rcp-commit-update-dialogs.md} §3, §4). Keeps the view-models headless-testable; the production
 * binding wraps {@code ProjectSpace} + {@code SynchronizationController} + {@code Canonization}:
 *
 * <ul>
 *   <li>{@link #pendingCanonized()} → {@code Canonization.canonize(projectSpace.pendingOperations())} — the exact
 *       payload {@code commit} sends;</li>
 *   <li>{@link #commit(LogMessage)} → {@code SynchronizationController.commit(log)};</li>
 *   <li>{@link #previewUpdate()} → the small additive client convenience (parity with {@code update()});</li>
 *   <li>{@link #update()} → {@code SynchronizationController.update()}.</li>
 * </ul>
 */
public interface SyncGateway {

    /** The canonized pending operations — what a commit will actually send. */
    List<AbstractOperation> pendingCanonized();

    /**
     * The <b>base</b> resolver of element ids to display names for the change tree (drill-down
     * {@code vellum-rcp-commit-update-dialogs.md} §2): the local project. The default is {@link NameResolver#byId()}
     * (a headless/fake gateway shows raw ids); the production binding resolves against the local working copy. Each
     * view-model then overlays the names captured in <em>its</em> change set (commit → pending, update → incoming) via
     * {@link NameResolver#withCapturedElements}, so a created/deleted element still resolves even when it is not (yet)
     * in the project.
     */
    default NameResolver names() {
        return NameResolver.byId();
    }

    /** Commit the pending change package with the given log message. */
    CommitResult commit(LogMessage log);

    /** Compute the incoming span without applying it (advisory; {@code update()} is authoritative). */
    UpdatePreview previewUpdate();

    /** Apply incoming changes; a CONFLICT hands off to the Merge Wizard (M6). */
    UpdateResult update();

    /**
     * The network half of {@link #update()} — ask what is incoming, mutate nothing.
     *
     * <p>Exposed so a host can take the round trip off its writer loop and hop back only for
     * {@link #applyUpdate}, and so an update can report a denominator it cannot know until this returns. A
     * gateway with no controller behind it (a test double, a reduced binding) inherits a default that fetches
     * nothing and reports it, rather than pretending the split is available.
     */
    default PendingUpdate fetchUpdate() {
        throw new UnsupportedOperationException("this gateway cannot separate the fetch from the apply");
    }

    /** The local half: integrate a span {@link #fetchUpdate} returned. <b>Mutates the model.</b> */
    default UpdateResult applyUpdate(PendingUpdate fetched, ProgressSink progress) {
        throw new UnsupportedOperationException("this gateway cannot separate the fetch from the apply");
    }

    /**
     * Report that a retry loop over this gateway spent its budget without converging — the one counter an
     * operator alerts on, since every other failure the client counts is a condition it handles.
     *
     * <p>Here because {@code CommitViewModel#push} runs such a loop and had no route to the counter: it gave up
     * silently until {@code EveryGiveUpIsCountedTest} said so. A binding with no controller behind it inherits a
     * default that reports nowhere, which is honest — a test double has no {@code ClientHealth} to count into —
     * and is deliberately <em>not</em> the shape {@code RebasingPush.Steps} uses, where an implementer must
     * answer because that is the seam the defect hid in.
     */
    default void recordRetriesExhausted(String operation, int attempts) {
    }

    /**
     * Locked update-then-commit as a single unit of work (spec §7.3). The server holds a lock across the update and
     * the commit so the two cannot interleave with another client's sync; a {@code CONFLICT} leaves the workspace
     * untouched (the caller updates and resolves, then syncs again). Maps to
     * {@code SynchronizationController.sync(log)}.
     */
    SyncResult sync(LogMessage log);

    /**
     * Locked update-then-commit under a merge {@code policy} (spec §7.3): the merge runs inside the server lock, so a
     * non-aborting policy integrates a stale writer's divergence and commits it atomically ({@code MERGED}) where the
     * abort-only {@link #sync(LogMessage)} would return {@code CONFLICT}. Maps to
     * {@code SynchronizationController.sync(log, policy)}. The default delegates to the abort-only {@link #sync(LogMessage)}
     * (ignoring the policy) so a gateway that does not implement locked merge keeps working; a real controller-backed
     * gateway overrides this to honor the policy.
     */
    default SyncResult sync(LogMessage log, HeadlessMergePolicy policy) {
        return sync(log);
    }

    /**
     * The project's conflict settings as committed at the newest head this gateway has seen, never including local
     * pending edits (docs/design/reserved-settings-model.md): what decides which policy an automatic resolution uses.
     * Empty when the project has none, and by default — a gateway with no controller behind it has no working copy to
     * read them from, and reporting none makes a host fall back to its local policy exactly as before.
     */
    default java.util.Optional<com.humanfactor.emf.repository.model.settings.ProjectSettings> projectSettings() {
        return java.util.Optional.empty();
    }

    /**
     * The current local-vs-incoming conflicts as a {@code ConflictInbox} a {@code MergeSession} resolves (M6). Built
     * from the project, the local pending operations, and the incoming span — call this after {@link #update()}
     * returns {@code CONFLICT}.
     *
     * <p>An empty inbox says the two sides do not <em>contend</em>; it does not say {@link #update()} will apply.
     * On a workspace with pending local work, any server divergence still returns {@code CONFLICT}, because the
     * pending operations would have to be re-recorded against the new base — which is the merge path
     * ({@link #resolveWith}), not the update path. Only a <em>clean</em> workspace fast-forwards. Both halves of
     * that distinction are pinned by {@code SyncGatewayContract}, which found this sentence overstated.
     */
    ConflictInbox conflicts();

    /**
     * Apply an interactively-resolved update, taking the per-conflict choice from {@code prompt} (a
     * {@code MergeSession}'s {@code prompt()}). Returns {@code MERGED} when the session is complete, or aborts
     * (leaving the workspace untouched) if the prompt returns {@code null} for any decision (M6).
     */
    UpdateResult resolveWith(InteractiveMergePolicy.MergeChoicePrompt prompt);
}
