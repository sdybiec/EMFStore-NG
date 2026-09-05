package com.humanfactor.emf.repository.server.tag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.version.VersionId;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * The behaviour every {@link TagStore} must share, run against the in-heap store and the database-backed one.
 *
 * <p>There was no shared contract while there was only one implementation, which is exactly how the durability
 * gap stayed invisible: the one store passed its own tests, and no test could ask whether a second store would
 * behave the same or whether one existed at all.
 *
 * <p>Deliberately not asserted: iteration order. {@link InMemoryTagStore} returns insertion order because a
 * {@code LinkedHashMap} is free; {@link JdbcTagStore} has no insertion order to return and sorts by name, and
 * inventing one from a rowid would differ between nodes. Pinning either would make one implementation wrong for
 * a property neither seam nor caller depends on.
 */
public abstract class TagStoreContract {

    private static final VersionId V1 = VersionId.of("v1");
    private static final VersionId V2 = VersionId.of("v2");

    /** A store for this implementation. Each call may return a new handle onto the same backing. */
    protected abstract TagStore store();

    protected String projectId() {
        return "P";
    }

    @Test
    void aTaggedNameResolvesToItsVersion() {
        TagStore tags = store();

        tags.tag(projectId(), "release", V1);

        assertEquals(Map.of("release", V1), tags.tags(projectId()));
    }

    @Test
    void reTaggingAnExistingNameMovesItRatherThanAddingASecond() {
        TagStore tags = store();
        tags.tag(projectId(), "release", V1);

        tags.tag(projectId(), "release", V2);

        assertEquals(Map.of("release", V2), tags.tags(projectId()),
                "a name is unique within a project — re-tagging moves it, like git tag -f");
    }

    @Test
    void severalNamesCanPointAtTheSameVersion() {
        TagStore tags = store();

        tags.tag(projectId(), "v1.0", V1);
        tags.tag(projectId(), "shipped", V1);

        assertEquals(Set.of("v1.0", "shipped"), tags.tags(projectId()).keySet());
    }

    @Test
    void removingATagReportsWhetherThereWasOne() {
        TagStore tags = store();
        tags.tag(projectId(), "release", V1);

        assertTrue(tags.removeTag(projectId(), "release"), "the tag was there");
        assertFalse(tags.removeTag(projectId(), "release"), "and is not there twice");
        assertEquals(Map.of(), tags.tags(projectId()));
    }

    @Test
    void tagsAreScopedToTheirProject() {
        TagStore tags = store();

        tags.tag(projectId(), "release", V1);
        tags.tag("other", "release", V2);

        assertEquals(Map.of("release", V1), tags.tags(projectId()));
        assertEquals(Map.of("release", V2), tags.tags("other"),
                "the same name in two projects is two tags, not a collision");
    }

    @Test
    void aProjectWithNoTagsReadsEmptyRatherThanFailing() {
        assertEquals(Map.of(), store().tags("never-tagged"));
    }
}
