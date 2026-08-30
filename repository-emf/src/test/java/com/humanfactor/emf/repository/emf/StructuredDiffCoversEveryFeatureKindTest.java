package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElementId;
import org.junit.jupiter.api.Test;

import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code StructuredEmfRepository.diff} decides which resources the sync loop reports as rewritten.
 *
 * <p>It compared type, single-valued attributes and references, so an element whose only change was a
 * multi-valued attribute, a feature map or a keyed map compared equal. The file on disk was still correct — the
 * integrated project is re-materialized unconditionally — but the resource was reported as {@code reused}, and
 * that report is what a consumer refreshes from and what the merge audit log records. A multi-valued
 * {@code EAttribute} is ordinary in EMF, so this was not an exotic shape.
 */
class StructuredDiffCoversEveryFeatureKindTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final ModelElementId OTHER = ModelElementId.fromString("other");

    /** Two projects identical but for {@code change}, applied to `book` in the second. */
    private static void assertDetected(String kind, Consumer<InMemoryModelElement> change) {
        InMemoryProject before = new InMemoryProject();
        before.addElement(new InMemoryModelElement(BOOK, "Book"));
        before.addElement(new InMemoryModelElement(OTHER, "Book"));

        InMemoryProject after = new InMemoryProject();
        InMemoryModelElement edited = new InMemoryModelElement(BOOK, "Book");
        change.accept(edited);
        after.addElement(edited);
        after.addElement(new InMemoryModelElement(OTHER, "Book"));

        var changed = StructuredEmfRepository.diff(before, after);
        assertEquals(java.util.Set.of(BOOK), changed, "a change to a " + kind + " must be detected");
    }

    @Test void aSingleValuedAttributeChangeIsDetected() {
        assertDetected("single-valued attribute", e -> e.setAttribute("title", "new"));
    }

    @Test void aReferenceChangeIsDetected() {
        assertDetected("reference", e -> e.references("author").add(OTHER));
    }

    @Test void aMultiValuedAttributeChangeIsDetected() {
        assertDetected("multi-valued attribute", e -> e.attributeValues("tags").add("fiction"));
    }

    @Test void aFeatureMapChangeIsDetected() {
        assertDetected("feature map", e -> e.featureMap("content").add(FeatureMapEntry.datatype("note", "n")));
    }

    @Test void aKeyedMapChangeIsDetected() {
        assertDetected("keyed map", e -> e.mapValues("byIsbn").put("isbn-1", MapValue.datatype("v")));
    }

    @Test void anIdenticalProjectReportsNothingChanged() {
        InMemoryProject a = new InMemoryProject();
        InMemoryModelElement one = new InMemoryModelElement(BOOK, "Book");
        one.setAttribute("title", "same");
        one.attributeValues("tags").add("fiction");
        one.featureMap("content").add(FeatureMapEntry.datatype("note", "n"));
        a.addElement(one);

        InMemoryProject b = new InMemoryProject();
        InMemoryModelElement two = new InMemoryModelElement(BOOK, "Book");
        two.setAttribute("title", "same");
        two.attributeValues("tags").add("fiction");
        two.featureMap("content").add(FeatureMapEntry.datatype("note", "n"));
        b.addElement(two);

        assertTrue(StructuredEmfRepository.diff(a, b).isEmpty(), "equal content must not be reported as changed");
    }
}
