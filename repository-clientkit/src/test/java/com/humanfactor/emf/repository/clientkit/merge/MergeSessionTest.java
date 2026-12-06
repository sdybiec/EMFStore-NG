package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeAbortedException;
import com.humanfactor.emf.repository.merge.MergeChoice;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless coverage of {@link MergeSession} (drill-down {@code vellum-rcp-merge-wizard.md}): rows from the
 * inbox, per-conflict resolution and Keep-All, and the {@link InteractiveMergePolicy.MergeChoicePrompt} it hands
 * the SDK {@code Merger} — including abort-on-unresolved via the real {@link InteractiveMergePolicy}.
 */
class MergeSessionTest {

    private static ConflictInbox inbox(List<Decision> decisions, String... softWarnings) {
        return new ConflictInbox(decisions, List.of(softWarnings));
    }

    @Test
    void rowsStartUnresolvedAndCarrySoftWarnings() {
        Decision d0 = MergeOps.decision("a", "b");
        Decision d1 = MergeOps.decision("c", "d");
        MergeSession session = new MergeSession(inbox(List.of(d0, d1), "soft: renamed vs moved"));

        assertTrue(session.hasConflicts());
        assertEquals(2, session.rows().size());
        assertFalse(session.isComplete());
        assertEquals(2, session.unresolvedCount());
        assertEquals(List.of("soft: renamed vs moved"), session.softWarnings());
        assertFalse(session.rows().get(0).isResolved());
    }

    @Test
    void perConflictChoicesDriveTheMergerPolicy() {
        Decision d0 = MergeOps.decision("a", "b");
        Decision d1 = MergeOps.decision("c", "d");
        MergeSession session = new MergeSession(inbox(List.of(d0, d1)));

        session.resolve(0, MergeChoice.ACCEPT_LOCAL);
        session.resolve(1, MergeChoice.ACCEPT_INCOMING);

        assertTrue(session.isComplete());
        assertEquals(0, session.unresolvedCount());

        // The real SDK policy the Merger would use, driven by this session's prompt.
        InteractiveMergePolicy policy = new InteractiveMergePolicy(session.prompt());
        assertEquals(MergeChoice.ACCEPT_LOCAL, policy.decide(d0));
        assertEquals(MergeChoice.ACCEPT_INCOMING, policy.decide(d1));
    }

    @Test
    void keepAllLocalResolvesEveryRowToLocal() {
        MergeSession session = new MergeSession(inbox(List.of(
                MergeOps.decision("a", "b"), MergeOps.decision("c", "d"))));
        session.keepAllLocal();
        assertTrue(session.isComplete());
        assertTrue(session.rows().stream().allMatch(r -> r.choice().orElseThrow() == MergeChoice.ACCEPT_LOCAL));
    }

    @Test
    void keepAllIncomingResolvesEveryRowToIncoming() {
        MergeSession session = new MergeSession(inbox(List.of(
                MergeOps.decision("a", "b"), MergeOps.decision("c", "d"))));
        session.keepAllIncoming();
        assertTrue(session.rows().stream().allMatch(r -> r.choice().orElseThrow() == MergeChoice.ACCEPT_INCOMING));
    }

    @Test
    void unresolvedDecisionAbortsTheMerge() {
        Decision d0 = MergeOps.decision("a", "b");
        Decision d1 = MergeOps.decision("c", "d");
        MergeSession session = new MergeSession(inbox(List.of(d0, d1)));
        session.resolve(0, MergeChoice.ACCEPT_LOCAL); // d1 left unresolved

        assertNull(session.prompt().choose(d1), "unresolved → prompt returns null (abort)");

        InteractiveMergePolicy policy = new InteractiveMergePolicy(session.prompt());
        assertThrows(MergeAbortedException.class, () -> policy.decide(d1));
    }

    /**
     * A session's prompt is a person's answers, and says so. The Merger accepts an answer to a conflict on the
     * project's own settings only from a prompt that does (docs/design/reserved-settings-model.md), so a session
     * whose prompt lost the mark would leave a Merge Wizard unable to settle the one kind of conflict that must go
     * to a person.
     */
    @Test
    void theSessionsPromptSaysAPersonAnswersIt() {
        MergeSession session = new MergeSession(inbox(List.of()));
        assertTrue(session.prompt().asksAPerson());
        assertTrue(new InteractiveMergePolicy(session.prompt()).asksAPerson());
    }
}
