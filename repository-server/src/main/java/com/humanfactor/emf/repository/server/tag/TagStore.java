package com.humanfactor.emf.repository.server.tag;

import com.humanfactor.emf.repository.version.VersionId;
import java.util.Map;

/**
 * Stores named version tags per project (spec §6.3 history view / drill-down {@code vellum-rcp-history-browser.md}):
 * a human label — {@code "v1.0"}, {@code "release"} — bound to a {@link VersionId}. A tag name is unique within a
 * project; re-tagging an existing name moves it to the new version (like {@code git tag -f}). The default is
 * in-memory ({@link InMemoryTagStore}); a deployment swaps in a durable implementation via
 * {@code RepositoryService.withTagStore} without touching callers.
 */
public interface TagStore {

    /** Binds {@code name} to {@code version} in {@code projectId}, moving the tag if the name already exists. */
    void tag(String projectId, String name, VersionId version);

    /** Removes the tag {@code name} from {@code projectId}; returns {@code true} if a tag was removed. */
    boolean removeTag(String projectId, String name);

    /** The tags of {@code projectId} as an immutable {@code name → version} map (empty if none). */
    Map<String, VersionId> tags(String projectId);
}
