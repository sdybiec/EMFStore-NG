package com.humanfactor.emf.repository.client.workspace.directory;

import com.humanfactor.emf.repository.model.ModelElementId;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P4 (offline-client spec §6.5.5): deterministic id-hash auto-rename — distinct across clients, idempotent. */
class AutoRenameTest {

    @Test void twoClientsSameNameDistinctIdsDoNotReCollide() {
        String a = AutoRename.autoName("Grimm", ModelElementId.fromString("id-alice"));
        String b = AutoRename.autoName("Grimm", ModelElementId.fromString("id-bob"));
        assertNotEquals(a, b, "different ids must yield different auto-names (no counter re-collision)");
        assertTrue(a.startsWith("Grimm-"));
        assertTrue(b.startsWith("Grimm-"));
    }

    @Test void deterministicForTheSameId() {
        ModelElementId id = ModelElementId.fromString("id-alice");
        assertEquals(AutoRename.autoName("Grimm", id), AutoRename.autoName("Grimm", id));
    }

    @Test void idempotentOnAnAlreadySuffixedName() {
        ModelElementId id = ModelElementId.fromString("id-alice");
        String once = AutoRename.autoName("Grimm", id);
        assertEquals(once, AutoRename.autoName(once, id));   // re-running does not stack suffixes
    }
}
