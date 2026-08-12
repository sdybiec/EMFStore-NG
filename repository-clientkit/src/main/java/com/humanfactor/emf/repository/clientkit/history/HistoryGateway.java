package com.humanfactor.emf.repository.clientkit.history;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;
import java.util.Map;

/**
 * The history/catalog seam behind the History Browser (drill-down {@code vellum-rcp-history-browser.md}). Keeps
 * the view-model headless-testable; the production binding wraps {@code RepositoryHttpClient}:
 *
 * <ul>
 *   <li>{@link #history} → {@code client.history} mapped to {@link HistoryEntry} (needs the flagged
 *       {@code VersionSummary} topology + tags);</li>
 *   <li>{@link #branches} → {@code client.branches};</li>
 *   <li>{@link #headOf} → {@code client.headOf};</li>
 *   <li>{@link #changesBetween} → {@code client.getChanges} (for Compare/Diff);</li>
 *   <li>{@link #tag}/{@link #removeTag}/{@link #tags} → {@code client.tag}/{@code removeTag}/{@code tags}.</li>
 * </ul>
 */
public interface HistoryGateway {

    List<HistoryEntry> history(String projectId, String branch);

    List<String> branches(String projectId);

    VersionId headOf(String projectId, String branch);

    List<AbstractOperation> changesBetween(String projectId, VersionId from, VersionId to);

    /** Attach a named tag to a version (requires WRITE). */
    void tag(String projectId, VersionId version, String name);

    /** Remove a named tag; returns whether it existed (requires WRITE). */
    boolean removeTag(String projectId, String name);

    /** The project's tags as {@code name → version}. */
    Map<String, VersionId> tags(String projectId);
}
