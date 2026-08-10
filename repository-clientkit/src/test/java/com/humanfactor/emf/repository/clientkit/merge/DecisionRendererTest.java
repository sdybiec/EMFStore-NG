package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.merge.Decision;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The basic {@link DecisionRenderer} label (drill-down {@code vellum-rcp-merge-wizard.md}). */
class DecisionRendererTest {

    @Test
    void rendersYoursVsIncoming() {
        Decision decision = MergeOps.decision("a", "b");
        assertEquals("yours [Leaf on a] vs incoming [Leaf on b]", DecisionRenderer.basic().render(decision));
    }

    @Test
    void sessionUsesTheRendererForRowDescriptions() {
        MergeSession session = new MergeSession(
                new com.humanfactor.emf.repository.client.workspace.ConflictInbox(
                        java.util.List.of(MergeOps.decision("x", "y")), java.util.List.of()));
        assertEquals("yours [Leaf on x] vs incoming [Leaf on y]", session.rows().get(0).description());
    }
}
