package com.humanfactor.emf.repository.client.workspace.directory;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P4 (spec §6): the folder overlay over the reserved structure — addressing, create, collisions. */
class DirectoryFacadeTest {

    private static DirectoryFacade facade() {
        return new DirectoryFacade(new ProjectSpace("proj", new InMemoryProject()));
    }

    @Test void pathAndIdRoundTrip() {
        DirectoryFacade dir = facade();
        ModelElementId fiction = dir.createFolder("", "Fiction");
        dir.createFolder("Fiction", "Classics");
        ModelElementId andersen = dir.createModel("Fiction/Classics", "Andersen", null);

        assertEquals(fiction, dir.resolve("Fiction"));
        assertEquals(andersen, dir.resolve("Fiction/Classics/Andersen"));
        assertEquals("Fiction/Classics/Andersen", dir.pathOf(andersen));
    }

    @Test void createGetsAFinalDistinctIdOffline() {
        DirectoryFacade dir = facade();
        ModelElementId a = dir.createFolder("", "A");
        ModelElementId b = dir.createFolder("", "B");
        assertNotEquals(a, b);
        assertEquals(a, dir.resolve("A"));   // id is stable and final, no server involved
    }

    @Test void renameAndCreateAreNoClobberByDefault() {
        DirectoryFacade dir = facade();
        dir.createFolder("", "A");
        ModelElementId b = dir.createFolder("", "B");
        assertThrows(DirectoryCollisionException.class, () -> dir.rename(b, "A"));
        assertThrows(DirectoryCollisionException.class, () -> dir.createFolder("", "A"));
    }

    @Test void renameWithAutoSuffixKeepsBoth() {
        DirectoryFacade dir = facade();
        dir.createFolder("", "A");
        ModelElementId b = dir.createFolder("", "B");
        dir.rename(b, "A", OnConflict.RENAME);
        assertEquals("A", dir.pathOf(dir.resolve("A")));   // original A intact
        assertTrue(dir.pathOf(b).startsWith("A-"), "renamed node keeps a distinct suffixed name");
    }

    @Test void moveHonoursFailSkipAndRename() {
        DirectoryFacade dir = facade();
        dir.createFolder("", "F1");
        dir.createFolder("", "F2");
        dir.createModel("F1", "Doc", null);
        ModelElementId a2 = dir.createModel("F2", "Doc", null);

        assertThrows(DirectoryCollisionException.class, () -> dir.move(a2, "F1"));       // FAIL default
        dir.move(a2, "F1", OnConflict.SKIP, null);
        assertEquals("F2/Doc", dir.pathOf(a2));                                          // skipped
        dir.move(a2, "F1", OnConflict.RENAME, null);
        assertTrue(dir.pathOf(a2).startsWith("F1/Doc-"));                                // renamed in
    }

    @Test void moveReplaceDisplacesTheExisting() {
        DirectoryFacade dir = facade();
        dir.createFolder("", "F1");
        dir.createFolder("", "F2");
        ModelElementId existing = dir.createModel("F1", "Doc", null);
        ModelElementId incoming = dir.createModel("F2", "Doc", null);

        dir.move(incoming, "F1", OnConflict.REPLACE, null);
        assertEquals("F1/Doc", dir.pathOf(incoming));
        assertTrue(dir.pathOf(existing).startsWith("F1/Doc-"), "displaced node auto-renamed (keep-orphan)");
    }

    @Test void typeMismatchIsHardRejected() {
        DirectoryFacade dir = facade();
        dir.createFolder("", "F");
        dir.createFolder("F", "Thing");                    // a Folder named Thing under F
        ModelElementId model = dir.createModel("", "Thing", null);  // a Model named Thing at root
        // replacing a Folder with a Model is structural — no strategy overrides it
        assertThrows(IllegalArgumentException.class, () -> dir.move(model, "F", OnConflict.REPLACE, null));
    }

    @Test void movingAFolderIntoItsOwnSubtreeIsRejected() {
        DirectoryFacade dir = facade();
        ModelElementId a = dir.createFolder("", "A");
        dir.createFolder("A", "B");
        assertThrows(IllegalArgumentException.class, () -> dir.move(a, "A/B"));  // cycle
    }

    @Test void searchIsScopedAndKindFiltered() {
        DirectoryFacade dir = facade();
        dir.createFolder("", "Fiction");
        dir.createModel("Fiction", "Grimm", null);
        dir.createModel("Fiction", "Andersen", null);
        dir.createModel("", "Atlas", null);

        List<SearchResult> inFiction = dir.search(new SearchQuery(null, "Fiction", NodeKind.MODEL, null));
        assertEquals(2, inFiction.size());
        assertTrue(inFiction.stream().allMatch(r -> r.path().startsWith("Fiction/")));
    }
}
