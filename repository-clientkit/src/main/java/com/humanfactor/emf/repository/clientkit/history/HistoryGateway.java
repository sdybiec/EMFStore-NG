package com.humanfactor.emf.repository.clientkit.history;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;

/**
 * The history/catalog seam behind the History Browser (drill-down {@code vellum-rcp-history-browser.md}). Keeps
 * the view-model headless-testable; the production binding wraps {@code RepositoryHttpClient}:
 *
 * <ul>
 *   <li>{@link #history} → {@code client.history} mapped to {@link HistoryEntry} (needs the flagged
 *       {@code VersionSummary} topology + tags);</li>
 *   <li>{@link #branches} → {@code client.branches};</li>
 *   <li>{@link #headOf} → {@code client.headOf};</li>
 *   <li>{@link #changesBetween} → {@code client.getChanges} (for Compare/Diff).</li>
 * </ul>
 */
public interface HistoryGateway {

    List<HistoryEntry> history(String projectId, String branch);

    List<String> branches(String projectId);

    VersionId headOf(String projectId, String branch);

    List<AbstractOperation> changesBetween(String projectId, VersionId from, VersionId to);
}
