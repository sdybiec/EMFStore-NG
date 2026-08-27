package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.directory.DirectoryFacade;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.function.Consumer;

/**
 * A task-shaped handle over one registered project space (design note
 * <a href="../../../../../../../../../../docs/design/vellum-sdk-golden-paths.md">golden-paths §Option&nbsp;1</a>).
 *
 * <p>Where {@link WorkspaceSdk} distributes each verb across a {@code (localName, …)} argument — so the caller must
 * hold the name and know which of thirty methods to reach for — a {@code WorkspaceProject} binds the name once and
 * surfaces the verbs on the object they act on: {@code p.edit(…)}, {@code p.push(…)}, {@code p.update()}. It owns no
 * new state; every call delegates to the façade, so the handle and {@link WorkspaceSdk#use(String)} always agree.
 *
 * <p>The headline verb is {@link #push(String)}: the optimistic <em>commit-with-rebase</em> loop that the sample had
 * to hand-roll (its {@code Librarian.syncWithRebase}) is promoted here to a first-class operation. It commits; on a
 * server-side rejection it {@link #update(HeadlessMergePolicy) updates} under the merge policy and retries, converging
 * the local pending onto the moved head. The one decision that changes correctness — the {@link HeadlessMergePolicy} —
 * stays explicit, defaulting only to the safe {@link AbortOnHardConflictPolicy} (which aborts rather than silently
 * dropping a conflicting edit); pass a policy to override.
 *
 * <p>This is the neutral, metamodel-agnostic flavor. An EMF-backed handle that also owns the notification-recorder
 * lifecycle (the suspend-around-update seam) layers on top per the note's Option&nbsp;2, mirroring the
 * {@code vellum-sdk} / {@code vellum-sdk-emf} split — it does not fuse EMF into this core.
 */
public final class WorkspaceProject {

    /** The safe default: abort the merge on a hard conflict rather than silently choosing a side (design note §Considerations). */
    public static final HeadlessMergePolicy DEFAULT_MERGE_POLICY = new AbortOnHardConflictPolicy();

    /** Upper bound on rebase rounds in {@link #push}, matching the sample's {@code Librarian} loop. */
    private static final int MAX_PUSH_ATTEMPTS = 16;

    private final WorkspaceSdk sdk;
    private final String name;

    WorkspaceProject(WorkspaceSdk sdk, String name) {
        this.sdk = sdk;
        this.name = name;
        sdk.use(name); // fail fast if the name is unregistered, and materialize the space + controller
    }

    // --- identity & state -------------------------------------------------------

    /** The local registry name this handle is bound to. */
    public String name() {
        return name;
    }

    /** The live model graph of the working copy (spec §5.3). */
    public Project model() {
        return space().project();
    }

    /** The version this working copy is based on, or {@code null} before the first checkout/share completes. */
    public VersionId baseVersion() {
        return space().baseVersion();
    }

    /** {@code true} when the working copy has uncommitted local operations in its pending log. */
    public boolean dirty() {
        return space().hasPendingOperations();
    }

    /** The underlying {@link ProjectSpace} — the SPI seam, for callers that need the low-level kit. */
    public ProjectSpace space() {
        return sdk.use(name);
    }

    // --- editing ----------------------------------------------------------------

    /**
     * A fresh metamodel-agnostic recorder installed on this space (spec §7.3): edits made through it mutate the
     * model and append the matching operations to the durable pending log in one step.
     */
    public ApiChangeRecorder edit() {
        return sdk.edit(name);
    }

    /**
     * Convenience overload: install a recorder, hand it to {@code editor}, and return this handle for chaining. The
     * common single-edit case reads linearly — {@code p.edit(r -> r.setAttribute(book, "title", "…")).push("retitle")}.
     */
    public WorkspaceProject edit(Consumer<ApiChangeRecorder> editor) {
        editor.accept(sdk.edit(name));
        return this;
    }

    // --- sync verbs -------------------------------------------------------------

    /**
     * One optimistic commit against the current base (spec §8.4) — the raw, single-attempt result. Callers that want
     * the rebase loop should prefer {@link #push(String)}; this stays for callers that branch on
     * {@link CommitResult.Status} themselves.
     */
    public CommitResult commit(String message) {
        return sdk.commit(name, message);
    }

    /**
     * Commit the local pending onto the server head, rebasing under {@code policy} as many rounds as the head keeps
     * moving, and return the committed {@link VersionId} (design note §Option&nbsp;1 — the promoted
     * {@code Librarian.syncWithRebase}).
     *
     * <ul>
     *   <li>{@code COMMITTED} → returns the new head version.</li>
     *   <li>{@code NOTHING_TO_COMMIT} → nothing was pending; returns the current {@link #baseVersion()}.</li>
     *   <li>{@code REJECTED} → the head moved; {@link #update(HeadlessMergePolicy) updates} under {@code policy} and
     *       retries. If that update reports a hard {@code CONFLICT} the policy declined to resolve, a
     *       {@link PushConflictException} is thrown carrying the live {@link #conflicts() inbox}.</li>
     *   <li>{@code INVALID} → the commit was structurally rejected; an {@link IllegalStateException} is thrown with the
     *       reported violations.</li>
     * </ul>
     */
    public VersionId push(String message, HeadlessMergePolicy policy) {
        for (int attempt = 0; attempt < MAX_PUSH_ATTEMPTS; attempt++) {
            CommitResult r = sdk.commit(name, message);
            switch (r.status()) {
                case COMMITTED -> { return r.newVersion(); }
                case NOTHING_TO_COMMIT -> { return baseVersion(); }
                case INVALID -> throw new IllegalStateException(
                        "commit of '" + name + "' was invalid: " + r.violations());
                case REJECTED -> {
                    UpdateResult u = sdk.update(name, policy);
                    if (u.status() == UpdateResult.Status.CONFLICT) {
                        throw new PushConflictException(name, conflicts());
                    }
                    // UPDATED / MERGED / UP_TO_DATE → head advanced, loop and re-commit
                }
            }
        }
        throw new IllegalStateException("push of '" + name + "' did not converge in "
                + MAX_PUSH_ATTEMPTS + " rounds");
    }

    /** {@link #push(String, HeadlessMergePolicy)} under the {@link #DEFAULT_MERGE_POLICY}. */
    public VersionId push(String message) {
        return push(message, DEFAULT_MERGE_POLICY);
    }

    /** Pull the server head into the working copy, merging under {@code policy} (spec §8.1). */
    public UpdateResult update(HeadlessMergePolicy policy) {
        return sdk.update(name, policy);
    }

    /** {@link #update(HeadlessMergePolicy)} under the {@link #DEFAULT_MERGE_POLICY}. */
    public UpdateResult update() {
        return sdk.update(name, DEFAULT_MERGE_POLICY);
    }

    /** Locked update-then-commit as one server-serialized step (spec §8.4), aborting on any hard conflict. */
    public SyncResult sync(String message) {
        return sdk.sync(name, message);
    }

    /**
     * Locked update-then-commit under {@code policy} (spec §8.4): the merge runs inside the server lock, so a
     * non-aborting policy integrates a stale writer's divergence and commits it atomically ({@code MERGED}) where the
     * default {@link #sync(String)} would conflict. An {@link com.humanfactor.emf.repository.merge.InteractiveMergePolicy}
     * is rejected — it would hold the lock across user prompts.
     */
    public SyncResult sync(String message, HeadlessMergePolicy policy) {
        return sdk.sync(name, message, policy);
    }

    /** Resolve the divergence against head through an operation-based merge, returning the decision record (offline-client spec §8.6). */
    public MergeResult resolve(HeadlessMergePolicy policy) {
        return sdk.resolve(name, policy);
    }

    // --- inspection --------------------------------------------------------------

    /** The unified conflict inbox against the server head (spec §8.2) — mutates nothing. */
    public ConflictInbox conflicts() {
        return sdk.conflicts(name);
    }

    /** A speculative merge preview under {@code policy} (spec §8.5) — mutates nothing. */
    public MergePreview previewUpdate(HeadlessMergePolicy policy) {
        return sdk.previewUpdate(name, policy);
    }

    /** The directory (file-tree) facade over this space (spec §12). */
    public DirectoryFacade dir() {
        return sdk.dir(name);
    }

    @Override
    public String toString() {
        return "WorkspaceProject[" + name + " @ " + baseVersion() + (dirty() ? " *dirty*" : "") + "]";
    }
}
