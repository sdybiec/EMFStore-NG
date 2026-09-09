package com.humanfactor.emf.repository.it.torture;

import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.api.UpdateSpan;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;
import java.util.Random;

/**
 * A {@link RepositoryEndpoint} whose commits sometimes <b>succeed without the client hearing so</b>.
 *
 * <h2>The fault every other axis leaves out</h2>
 * The harness can stop a client mid-write and stop a server mid-commit. Between them sits the case neither
 * produces: the request arrived, the server did the work, and the answer never came back. The client is then in
 * the one position where it genuinely cannot tell what happened — and it is not a rare position. It is what every
 * dropped connection, load-balancer timeout and process restart between accept and reply looks like from the far
 * end.
 *
 * <p>This session found one of those by accident rather than by test: a pooled keep-alive connection the server had
 * closed produced {@code EOF reached while reading} on one full-reactor run in twenty, and the fix was a retry.
 * A retry is only safe if a retried commit cannot do damage — and nothing exercised that under the fault that
 * provokes it. This does.
 *
 * <h2>Two failures that look identical to a client and are not</h2>
 * <ul>
 *   <li><b>Lost request</b> — the call throws <em>before</em> the server sees it. Nothing happened, and a retry
 *       is trivially safe. Included because a client cannot distinguish it from the other one, so a scenario that
 *       only ever produced the dangerous case would be testing a client that is luckier than a real one.</li>
 *   <li><b>Lost response</b> — the call reaches the server, the commit <em>lands</em>, and then the answer is
 *       thrown away. The client retries carrying the same token and the same base, and what happens next is the
 *       subject: measured, the server's token lookup is <em>not</em> what stops a second commit (the base the
 *       retry carries is already stale, and the ordinary optimistic check refuses it) — it is what stops the
 *       client rebasing against its own committed work on every attempt until its budget runs out. See
 *       {@code LostAnswerTortureTest}, whose falsification established that and corrected the story this class
 *       was first written with.</li>
 * </ul>
 *
 * <p>Only {@code commit} lies. A lost read is a client that fetches again and gets the same answer; there is no
 * state to duplicate and nothing the injection would prove. Confining the fault to the one call where it can
 * corrupt something keeps a failing run pointed at the mechanism instead of at the noise.
 */
final class LyingEndpoint implements RepositoryEndpoint {

    /** Thrown in place of a commit's answer — a request whose fate the client cannot determine. */
    static final class LostAnswer extends RuntimeException {

        private static final long serialVersionUID = 1L;

        LostAnswer(boolean serverSawIt) {
            super(serverSawIt
                    ? "the commit reached the server and its answer was lost"
                    : "the commit never reached the server");
        }
    }

    private final RepositoryEndpoint delegate;
    private final Random rnd;
    private final double probability;
    private int lostResponses;
    private int lostRequests;

    /**
     * @param seed seeded per actor from the scenario seed, so which calls lie is reproducible even though the
     *             harness's other tiers are not
     */
    LyingEndpoint(RepositoryEndpoint delegate, double probability, long seed) {
        this.delegate = delegate;
        this.probability = probability;
        this.rnd = new Random(seed);
    }

    /** Commits whose answer was thrown away after the server had done the work — the exactly-once cases. */
    int lostResponses() {
        return lostResponses;
    }

    /** Commits refused before the server saw them; counted separately because they prove much less. */
    int lostRequests() {
        return lostRequests;
    }

    @Override
    public Version commit(String projectId, String branch, VersionId expectedBase, ChangePackage changePackage,
                          LogMessage log, String owner) {
        return commit(projectId, branch, expectedBase, changePackage, log, owner, null);
    }

    @Override
    public Version commit(String projectId, String branch, VersionId expectedBase, ChangePackage changePackage,
                          LogMessage log, String owner, CommitToken token) {
        if (rnd.nextDouble() >= probability) {
            return delegate.commit(projectId, branch, expectedBase, changePackage, log, owner, token);
        }
        // Half the faults are decided before the call and half after it. Deciding after means the commit really
        // did happen, which is the only way to put the client in the position the token exists for.
        if (rnd.nextBoolean()) {
            lostRequests++;
            throw new LostAnswer(false);
        }
        Version created = delegate.commit(projectId, branch, expectedBase, changePackage, log, owner, token);
        lostResponses++;
        throw new LostAnswer(true); // it landed; the client will never know from this call
    }

    // ---- everything else is forwarded untouched ---------------------------------------------------------------

    @Override public VersionId headOf(String projectId, String branch) {
        return delegate.headOf(projectId, branch);
    }

    @Override public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
        return delegate.getChanges(projectId, from, to);
    }

    @Override public UpdateSpan update(String projectId, String branch, VersionId base) {
        return delegate.update(projectId, branch, base);
    }

    @Override public LockToken acquireLock(String projectId, String owner) {
        return delegate.acquireLock(projectId, owner);
    }

    @Override public void releaseLock(String projectId, LockToken token) {
        delegate.releaseLock(projectId, token);
    }
}
