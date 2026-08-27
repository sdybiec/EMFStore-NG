package com.humanfactor.emf.repository.integrity;

import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P4 (offline-client spec §6.4): per-folder sibling-name uniqueness as a soft integrity constraint. */
class SiblingUniquenessConstraintTest {

    private static final ModelElementId PARENT = ModelElementId.fromString("folder-parent");

    private static InMemoryModelElement folder(String id, String name, ModelElementId parent) {
        InMemoryModelElement f = new InMemoryModelElement(ModelElementId.fromString(id), "Folder");
        f.setAttribute("name", name);
        if (parent != null) f.references("container").add(parent);
        return f;
    }

    @Test void duplicateSiblingNamesAreFlagged() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(folder("a", "Dup", PARENT));
        p.addElement(folder("b", "Dup", PARENT));

        List<IntegrityViolation> violations = new SiblingUniquenessConstraint().check(p);
        assertEquals(1, violations.size());
        assertEquals(2, violations.get(0).elements().size());
        assertEquals("sibling-name-unique", violations.get(0).constraint());
    }

    @Test void sameNameUnderDifferentParentsIsFine() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(folder("a", "Dup", ModelElementId.fromString("parent-1")));
        p.addElement(folder("b", "Dup", ModelElementId.fromString("parent-2")));
        assertTrue(new SiblingUniquenessConstraint().check(p).isEmpty(), "per-folder, not global");
    }

    @Test void distinctNamesAreClean() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(folder("a", "Fiction", PARENT));
        p.addElement(folder("b", "Reference", PARENT));
        assertTrue(new SiblingUniquenessConstraint().check(p).isEmpty());
    }
}
