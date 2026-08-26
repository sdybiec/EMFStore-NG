package com.humanfactor.emf.repository.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Pins the invariant that lets {@link InMemoryModelElement} allocate its five feature maps lazily:
 * <b>{@code null} and empty are the same element</b>. Every element in a model carries attributes, references,
 * map-valued features, feature maps and many-valued attributes, and a typical element uses one of the five;
 * eagerly allocating all five made the unused ones 43% of a model's retained heap, so they are now {@code null}
 * until first written.
 *
 * <p>That is only safe if nothing can tell the two states apart. Three things have to hold, and each is a test
 * below: an untouched element must <i>read</i> as empty rather than throwing; it must be <i>equal</i>, with an
 * equal hash, to an element whose storage was allocated and then left empty; and it must survive {@code deepCopy}
 * and Java serialization — the two ways an element is duplicated on the wire and in operations — in both
 * directions, including a stream written before the field was ever populated.
 */
class InMemoryModelElementTest {

    private static InMemoryModelElement bare() {
        return new InMemoryModelElement(ModelElementId.fromString("e1"), "Writer");
    }

    /** The same identity, with every kind of storage allocated but left empty. */
    private static InMemoryModelElement touchedButEmpty() {
        InMemoryModelElement element = bare();
        element.references("friends");
        element.mapValues("index");
        element.featureMap("people");
        element.attributeValues("nicknames");
        element.setAttribute("firstName", "Ada");
        element.setAttribute("firstName", null); // set, then cleared — the map exists and is empty
        return element;
    }

    private static InMemoryModelElement populated() {
        InMemoryModelElement element = bare();
        element.setAttribute("firstName", "Ada");
        element.setAttribute("lastName", "Lovelace");
        element.references("friends").add(ModelElementId.fromString("e2"));
        element.mapValues("index").put("k", MapValue.datatype("v"));
        element.featureMap("people").add(FeatureMapEntry.ref("writers", ModelElementId.fromString("e2")));
        element.attributeValues("nicknames").add("Ada L.");
        return element;
    }

    @Nested
    @DisplayName("an untouched element reads as empty")
    class ReadsAsEmpty {

        @Test
        void everyReadAccessorReturnsAnEmptyMap() {
            InMemoryModelElement element = bare();
            assertTrue(element.attributes().isEmpty());
            assertTrue(element.allReferences().isEmpty());
            assertTrue(element.allMaps().isEmpty());
            assertTrue(element.allFeatureMaps().isEmpty());
            assertTrue(element.allMultiAttributes().isEmpty());
        }

        @Test
        void gettingAnUnsetAttributeIsNullNotAFailure() {
            assertNull(bare().getAttribute("firstName"));
        }

        @Test
        @DisplayName("clearing an attribute that was never set allocates nothing and does not fail")
        void clearingAnUnsetAttributeIsANoOp() {
            InMemoryModelElement element = bare();
            element.setAttribute("firstName", null);
            assertTrue(element.attributes().isEmpty());
        }

        @Test
        @DisplayName("the read views are unmodifiable while absent, which is what 'a read view' has always meant")
        void readViewsRejectMutationWhileAbsent() {
            InMemoryModelElement element = bare();
            assertThrows(UnsupportedOperationException.class, () -> element.attributes().put("firstName", "Ada"));
            assertThrows(UnsupportedOperationException.class, () -> element.allReferences().put("friends", List.of()));
            assertThrows(UnsupportedOperationException.class, () -> element.allMaps().put("index", Map.of()));
            assertThrows(UnsupportedOperationException.class, () -> element.allFeatureMaps().put("people", List.of()));
            assertThrows(UnsupportedOperationException.class,
                    () -> element.allMultiAttributes().put("nicknames", List.of()));
        }

        @Test
        @DisplayName("the write accessors still hand back live, write-through collections")
        void writeAccessorsAreWriteThrough() {
            InMemoryModelElement element = bare();
            element.references("friends").add(ModelElementId.fromString("e2"));
            element.mapValues("index").put("k", MapValue.datatype("v"));
            element.featureMap("people").add(FeatureMapEntry.datatype("names", "Ada"));
            element.attributeValues("nicknames").add("Ada L.");

            assertEquals(List.of(ModelElementId.fromString("e2")), element.allReferences().get("friends"));
            assertEquals(MapValue.datatype("v"), element.allMaps().get("index").get("k"));
            assertEquals(1, element.allFeatureMaps().get("people").size());
            assertEquals(List.of("Ada L."), element.allMultiAttributes().get("nicknames"));

            // and the same call returns the same live collection, not a fresh one
            assertSame(element.references("friends"), element.references("friends"));
        }
    }

    @Nested
    @DisplayName("absent storage is indistinguishable from empty storage")
    class AbsentEqualsEmpty {

        @Test
        void equalToAnElementWhoseStorageWasAllocatedAndLeftEmpty() {
            assertEquals(bare(), touchedButEmpty());
            assertEquals(touchedButEmpty(), bare());
        }

        @Test
        void andHashesTheSame() {
            assertEquals(bare().hashCode(), touchedButEmpty().hashCode());
        }

        @Test
        void andRendersTheSame() {
            assertEquals(bare().toString(), touchedButEmpty().toString());
        }

        @Test
        void butIsStillUnequalToAnElementThatActuallyCarriesSomething() {
            assertFalse(bare().equals(populated()));
            assertFalse(populated().equals(bare()));
        }
    }

    @Nested
    @DisplayName("duplication preserves the invariant in both directions")
    class Duplication {

        @Test
        void deepCopyOfABareElementIsEqualAndStillBare() {
            InMemoryModelElement copy = bare().deepCopy();
            assertEquals(bare(), copy);
            assertTrue(copy.allReferences().isEmpty());
            // still lazily absent, so the copy did not quietly re-introduce the eager allocation
            assertThrows(UnsupportedOperationException.class, () -> copy.allReferences().put("friends", List.of()));
        }

        @Test
        void deepCopyOfAPopulatedElementIsEqualAndIndependent() {
            InMemoryModelElement original = populated();
            InMemoryModelElement copy = original.deepCopy();
            assertEquals(original, copy);

            copy.setAttribute("firstName", "Grace");
            copy.references("friends").add(ModelElementId.fromString("e3"));
            copy.mapValues("index").put("k2", MapValue.datatype("v2"));
            copy.featureMap("people").add(FeatureMapEntry.datatype("names", "Grace"));
            copy.attributeValues("nicknames").add("Amazing Grace");

            assertEquals(populated(), original, "mutating the copy must not reach the original");
            assertNotSame(original.allReferences().get("friends"), copy.allReferences().get("friends"));
        }

        @Test
        void javaSerializationRoundTripsABareElement() throws Exception {
            InMemoryModelElement restored = roundTrip(bare());
            assertEquals(bare(), restored);
            assertTrue(restored.attributes().isEmpty());
            assertTrue(restored.allFeatureMaps().isEmpty());
            // and the restored element is still writable — null storage must not be a one-way door
            restored.setAttribute("firstName", "Ada");
            assertEquals("Ada", restored.getAttribute("firstName"));
        }

        @Test
        void javaSerializationRoundTripsAPopulatedElement() throws Exception {
            InMemoryModelElement restored = roundTrip(populated());
            assertEquals(populated(), restored);
            assertEquals("Ada", restored.getAttribute("firstName"));
            assertEquals(1, restored.allFeatureMaps().get("people").size());
            assertEquals(List.of("Ada L."), restored.allMultiAttributes().get("nicknames"));
        }

        @Test
        @DisplayName("a stream written with empty storage deserializes equal to one written with none")
        void streamsOfBothStatesAgree() throws Exception {
            assertEquals(roundTrip(bare()), roundTrip(touchedButEmpty()));
        }

        private static InMemoryModelElement roundTrip(InMemoryModelElement element) throws Exception {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
                out.writeObject(element);
            }
            try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
                return (InMemoryModelElement) readOne(in);
            }
        }

        private static Object readOne(ObjectInputStream in) throws IOException, ClassNotFoundException {
            return in.readObject();
        }
    }
}
