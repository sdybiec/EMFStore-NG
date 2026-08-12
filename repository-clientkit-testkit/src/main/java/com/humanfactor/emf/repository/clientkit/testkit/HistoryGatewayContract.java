package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.history.HistoryEntry;
import com.humanfactor.emf.repository.clientkit.history.HistoryGateway;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The behavioural contract every {@link HistoryGateway} must satisfy (ADR 0004 conformance TCK). Extend it and
 * provide, from {@link #gateway()}, a history with at least two versions on {@link #branch()} — a root plus at
 * least one commit that changed something. The cases derive the topology from the gateway itself, so they pin the
 * fake and the production {@code HttpHistoryGateway} to the same graph semantics: exactly one root
 * ({@code previous == null}), every {@code previous} resolving within the history, {@code headOf} being the tip, and
 * {@code changesBetween(root, head)} spanning the committed change — precisely where the M7 topology extension could
 * drift between implementations.
 */
public abstract class HistoryGatewayContract {

    /** A gateway seeded with a rooted, multi-version history. Same instance per test. */
    protected abstract HistoryGateway gateway();

    /** A project the seeded history belongs to. */
    protected abstract String projectId();

    /** The branch the seeded history is on (defaults to the trunk). */
    protected String branch() {
        return Branch.DEFAULT;
    }

    /** The single tag the fixture must place on the <em>head</em> version, so tag surfacing can be pinned. */
    protected abstract String headTag();

    private List<HistoryEntry> history() {
        return gateway().history(projectId(), branch());
    }

    @Test
    void historyIsARootedChain() {
        List<HistoryEntry> history = history();
        assertFalse(history.isEmpty(), "a shared project has a history");
        assertEquals(1, history.stream().filter(HistoryEntry::isRoot).count(), "exactly one root (previous == null)");

        Set<VersionId> ids = history.stream().map(HistoryEntry::id).collect(Collectors.toSet());
        for (HistoryEntry entry : history) {
            if (!entry.isRoot()) {
                assertTrue(ids.contains(entry.previous()), "a non-root's previous resolves within the history");
            }
        }
    }

    @Test
    void headOfIsTheTipOfHistory() {
        VersionId head = gateway().headOf(projectId(), branch());
        List<HistoryEntry> history = history();
        Set<VersionId> ids = history.stream().map(HistoryEntry::id).collect(Collectors.toSet());

        assertTrue(ids.contains(head), "headOf is a version in the history");
        assertTrue(history.stream().noneMatch(entry -> head.equals(entry.previous())), "nothing follows the head");
    }

    @Test
    void branchesIncludesTheQueriedBranch() {
        assertTrue(gateway().branches(projectId()).contains(branch()));
    }

    @Test
    void tagsSurfaceOnlyOnTheirVersion() {
        VersionId head = gateway().headOf(projectId(), branch());
        List<HistoryEntry> history = history();
        HistoryEntry headEntry = history.stream().filter(entry -> head.equals(entry.id())).findFirst().orElseThrow();

        assertTrue(headEntry.isTagged(), "the tagged head version reports a tag");
        assertTrue(headEntry.tags().contains(headTag()), "the head carries the fixture's tag");
        assertTrue(history.stream().filter(entry -> !head.equals(entry.id())).noneMatch(HistoryEntry::isTagged),
                "a tag surfaces only on the version it points at");
    }

    @Test
    void tagAndRemoveRoundTrip() {
        VersionId root = history().stream().filter(HistoryEntry::isRoot).findFirst().orElseThrow().id();
        String name = "contract-roundtrip-tag";

        gateway().tag(projectId(), root, name);
        assertEquals(root, gateway().tags(projectId()).get(name), "the new tag points at the tagged version");

        assertTrue(gateway().removeTag(projectId(), name), "removing an existing tag reports true");
        assertFalse(gateway().tags(projectId()).containsKey(name), "the tag is gone after removal");
    }

    @Test
    void changesBetweenRootAndHeadSpanTheCommittedChange() {
        List<HistoryEntry> history = history();
        HistoryEntry root = history.stream().filter(HistoryEntry::isRoot).findFirst().orElseThrow();
        VersionId head = gateway().headOf(projectId(), branch());
        assertFalse(root.id().equals(head), "the seeded history has more than one version");
        assertFalse(gateway().changesBetween(projectId(), root.id(), head).isEmpty(),
                "the committed operations span root → head");
    }
}
