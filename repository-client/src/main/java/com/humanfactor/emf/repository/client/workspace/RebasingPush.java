package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * Commit the local pending onto the server head, rebasing for as many rounds as the head keeps moving — the
 * optimistic counterpart to the server's locked {@code sync}, with no stack of its own.
 *
 * <h2>Why this is a class and not a method on one of the two stacks</h2>
 * This loop was {@link WorkspaceProject#push(String, com.humanfactor.emf.repository.merge.HeadlessMergePolicy,
 * SyncRetry)}'s body, written against {@code WorkspaceSdk}. The workbench reaches the server through a different
 * stack — {@code SyncGateway} → {@code SynchronizationController} — and so could not use it, which is why its
 * Sync action used the *locked* {@code sync} and froze the display thread for two round trips
 * ({@code display-thread-transport-calls.txt}, and {@code docs/design/the-workbench-sync-lock.md} for the
 * decision).
 *
 * <p>The fix is not a second copy. The loop needs four things and neither stack by name, so it takes them as
 * {@link Steps}: both callers supply their own, and there is one place where the retry semantics live. It lives
 * in this module rather than in the kit because {@code clientkit} depends on {@code client} and not the other
 * way round — a loop in the kit could not have served {@code WorkspaceProject}.
 *
 * <h2>The two refusals are not the same refusal</h2>
 * A commit comes back {@code REJECTED} for two reasons that want opposite responses, and telling them apart is
 * the substance of this loop rather than an optimisation:
 *
 * <ul>
 *   <li><b>locked by another client</b> — the head has <em>not</em> moved. Updating is a round trip that returns
 *       {@code UP_TO_DATE} and changes nothing; only waiting helps. So wait and re-commit.</li>
 *   <li><b>stale base</b> — the head moved. Waiting alone changes nothing; the pending has to be rebased onto
 *       the new head. So update under the caller's policy, then wait, then re-commit.</li>
 * </ul>
 *
 * <p>The wait after a successful update is not politeness: without it every contender re-commits the instant the
 * winner lands, and under contention none of them converges.
 *
 * <h2>What it does not do</h2>
 * It does not decide the merge policy, the retry budget or what a caller tells its user — those are the
 * caller's, which is the division {@link SyncRefusal} already draws. And it is not atomic: between a successful
 * update and the re-commit, another client can land a version, which is the whole trade against the locked
 * {@code sync} and is paid for by the retry rather than by a lock.
 */
public final class RebasingPush {

    private RebasingPush() {
    }

    /**
     * The four things the loop needs, so that it needs neither {@code WorkspaceSdk} nor {@code SyncGateway}.
     *
     * <p>{@link #update()} carries the caller's merge policy already applied — the two stacks disagree about
     * whether a policy is a parameter ({@code WorkspaceSdk#update(name, policy)}) or fixed by the gateway
     * ({@code SyncGateway#update()}), and binding it here is what lets one loop serve both.
     */
    public interface Steps {

        /** One optimistic commit attempt against the current base. */
        CommitResult commit();

        /** Pull the server head into the working copy, under whatever policy this caller chose. */
        UpdateResult update();

        /** The live conflict inbox, read only to populate {@link PushConflictException}. */
        ConflictInbox conflicts();

        /** The version to report when there was nothing pending to commit. */
        VersionId baseVersion();

        /**
         * Tell the caller's health reporting that the budget was spent without converging.
         *
         * <p><b>Named {@code recordRetriesExhausted} on purpose, and not defaulted to nothing on purpose
         * either.</b> {@code retriesExhausted} is the one counter an operator alerts on — every other failure
         * the client counts is a condition it handles, and this is the client stopping — so
         * {@code EveryGiveUpIsCountedTest} scans for a {@code recordRetriesExhausted(} beside every
         * {@code new SyncNotConvergedException(}. That scan caught this seam twice: once because it was called
         * {@code retriesExhausted} and the scan could not see it, and once because the kit's caller had quietly
         * inherited an empty default and was giving up without counting. A no-op default here would make the
         * second mistake available again, so there is none: an implementer has to say where the report goes,
         * even if the answer is nowhere.
         */
        void recordRetriesExhausted(String operation, int attempts);
    }

    /**
     * Run the loop until the commit lands or {@code retry}'s budget is spent.
     *
     * @param operation a label for the exceptions and the wait reports ({@code "push"}, {@code "sync"}) — it is
     *                  what a reader sees when a budget runs out, so it should name the verb the user invoked
     * @param subject   the project this is about, for the same messages
     * @return the version the commit landed, or {@code baseVersion()} when nothing was pending
     * @throws PushConflictException      the update hit a conflict the caller's policy declined to resolve; carries
     *                                    the live inbox so an interactive caller can open a merge over it
     * @throws IllegalStateException      the commit was structurally invalid, with the reported violations
     * @throws SyncNotConvergedException  the budget was spent, or the wait was interrupted, without landing
     */
    public static VersionId run(String operation, String subject, Steps steps, SyncRetry retry) {
        SyncRetry.Budget budget = retry.begin();
        // The cause of the LAST wait, carried to the give-up report. SyncNotConvergedException has a detail
        // parameter whose own javadoc is the argument for filling it in -- it "separates the two ways this
        // exception happens, which look identical without it" -- and this loop was building a Cause for every
        // pause and discarding it. WorkspaceSdk's locked path has always passed one; the optimistic path threw
        // the information away, so "did not converge" arrived with no way to tell contention from a moved head.
        SyncWait.Cause lastWait = null;
        while (budget.mayAttempt()) {
            budget.attempted();
            CommitResult result = steps.commit();
            switch (result.status()) {
                case COMMITTED -> {
                    return result.newVersion();
                }
                case NOTHING_TO_COMMIT -> {
                    return steps.baseVersion();
                }
                case INVALID -> throw new IllegalStateException(
                        "commit of '" + subject + "' was invalid: " + result.violations());
                case REJECTED -> {
                    if (result.isLockedByOther()) {
                        // The head has not moved: only the wait helps. See the class note.
                        lastWait = SyncWait.Cause.lockHeld(operation, subject, null, null);
                        if (!budget.pause(lastWait)) {
                            break;
                        }
                        continue;
                    }
                    UpdateResult updated = steps.update();
                    if (updated.status() == UpdateResult.Status.CONFLICT) {
                        throw new PushConflictException(subject, steps.conflicts());
                    }
                    // UPDATED / MERGED / UP_TO_DATE → the head advanced and the pending is rebased onto it.
                    lastWait = SyncWait.Cause.headMoved(operation, subject);
                    if (!budget.pause(lastWait)) {
                        break; // interrupted — let the interrupt stand rather than spinning through it
                    }
                }
                default -> throw new IllegalStateException(
                        "unhandled commit status " + result.status() + " for '" + subject + "'");
            }
        }
        steps.recordRetriesExhausted(operation, budget.attempts());
        throw new SyncNotConvergedException(operation, subject, budget.attempts(), budget.elapsed(),
                lastWait == null ? null : lastWait.giveUpDetail());
    }
}
