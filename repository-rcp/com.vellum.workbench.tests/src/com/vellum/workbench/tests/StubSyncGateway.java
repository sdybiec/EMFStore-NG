package com.vellum.workbench.tests;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.UpdatePreview;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;

/**
 * A {@link SyncGateway} whose every method <b>refuses</b>, for tests that drive one workbench seam and want to
 * know exactly which gateway calls it makes.
 *
 * <h2>Why refusing beats returning something harmless</h2>
 * These tests are about <em>which thread</em> a round trip happens on, so the gateway stands in for the network.
 * A stub returning empty values everywhere would let a seam quietly start calling {@code update()} or
 * {@code commit()} and say nothing; each refusal here names the method instead, so a changed call pattern
 * reports itself rather than passing. Override only what the seam under test is expected to call — anything
 * else it touches fails the test by name.
 *
 * <p>Not {@code abstract}, so a test can write {@code new StubSyncGateway() { … }} and override one method.
 *
 * <h2>The UpdatePreview to import is the kit's, not repository.client's</h2>
 * {@code SyncGateway} declares {@code previewUpdate()} with <b>no import</b>, so the return type resolves to
 * its own package: {@code clientkit.sync.UpdatePreview}, which carries a {@code versionCount} that
 * {@code repository.client.UpdatePreview} does not. Both types exist and the compiler's first complaint names
 * the wrong one — that cost a Tycho build when this stub was first written inline in a test.
 */
class StubSyncGateway implements SyncGateway {

    @Override
    public List<AbstractOperation> pendingCanonized() {
        throw unexpected("pendingCanonized");
    }

    @Override
    public CommitResult commit(LogMessage log) {
        throw unexpected("commit");
    }

    @Override
    public UpdatePreview previewUpdate() {
        throw unexpected("previewUpdate");
    }

    @Override
    public UpdateResult update() {
        throw unexpected("update");
    }

    @Override
    public SyncResult sync(LogMessage log) {
        throw unexpected("sync");
    }

    @Override
    public ConflictInbox conflicts() {
        throw unexpected("conflicts");
    }

    @Override
    public UpdateResult resolveWith(InteractiveMergePolicy.MergeChoicePrompt prompt) {
        throw unexpected("resolveWith");
    }

    static AssertionError unexpected(String method) {
        return new AssertionError("the seam under test called SyncGateway#" + method
                + ", which this stub does not implement — if that is correct, override it in the test that "
                + "expects it, so the call is stated rather than tolerated");
    }
}
