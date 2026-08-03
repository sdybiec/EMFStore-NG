package com.humanfactor.emf.repository.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ModelElementIdTest {

    @Test
    void randomIdsAreUnique() {
        assertNotEquals(ModelElementId.create(), ModelElementId.create());
    }

    @Test
    void fromStringRoundTrips() {
        ModelElementId id = ModelElementId.fromString("abc");
        assertEquals("abc", id.value());
        assertEquals(ModelElementId.fromString("abc"), id);
    }

    @Test
    void emptyIdRejected() {
        assertThrows(IllegalArgumentException.class, () -> ModelElementId.fromString(""));
        assertThrows(IllegalArgumentException.class, () -> ModelElementId.fromString(null));
    }

    @Test
    void derivationIsDeterministic() {
        ModelElementId parent = ModelElementId.fromString("book-1");
        ModelElementId a = ModelElementId.deriveFrom(parent, "writtenBy");
        ModelElementId b = ModelElementId.deriveFrom(parent, "writtenBy");
        assertEquals(a, b, "same (parent, discriminator) must derive the same id");
    }

    @Test
    void derivationVariesByDiscriminatorAndParent() {
        ModelElementId parent = ModelElementId.fromString("book-1");
        assertNotEquals(ModelElementId.deriveFrom(parent, "writtenBy"),
                ModelElementId.deriveFrom(parent, "illustratedBy"));
        assertNotEquals(ModelElementId.deriveFrom(ModelElementId.fromString("book-2"), "writtenBy"),
                ModelElementId.deriveFrom(parent, "writtenBy"));
    }
}
