package com.humanfactor.emf.repository.model;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * A live EMF element shows derived features in its views that its neutral content does not carry, and writing to them
 * writes to the features they are derived from. The Extended Library has both kinds: {@code Writer.name}, whose setter
 * splits a name into first and last, and {@code Library.books}, a view of {@code stock}. The first ordinary run with the
 * overlay as the default ({@code ExtendedLibraryGoldenPathsTourTest}) found the diff writing both: null into
 * {@code name}, which erased the writer's names, and an empty {@code books}, which emptied the library.
 *
 * <p>Here a stand-in base behaves the same way without EMF, and a merge that only retitles a book must leave the
 * writer's names and the library's stock as they were.
 */
class OverlayDiffLeavesDerivedFeaturesAloneTest {

    private static ModelElementId id(String s) {
        return ModelElementId.fromString(s);
    }

    @Test
    void aRetitleLeavesTheDerivedNameAndTheDerivedListAlone() {
        InMemoryProject content = new InMemoryProject();
        ModelElement writer = ModelElement.create(id("w0"), "Writer");
        writer.setAttribute("firstName", "Isaac");
        writer.setAttribute("lastName", "Asimov");
        content.addElement(writer);
        ModelElement book = ModelElement.create(id("b0"), "Book");
        book.setAttribute("title", "Foundation");
        content.addElement(book);
        ModelElement library = ModelElement.create(id("lib"), "Library");
        library.references("stock").add(id("b0"));
        content.addElement(library);
        Project live = new Liveish(content);

        OverlayProject overlay = new OverlayProject(live);
        // What a merge does: retitles the book, and on its way touches the writer and the library — reading a list the
        // library does not have, which the neutral model answers by creating it empty.
        overlay.element(id("b0")).setAttribute("title", "Foundation and Empire");
        overlay.element(id("w0"));
        overlay.element(id("lib")).references("books");

        OverlayDiff.apply(overlay);

        assertEquals("Foundation and Empire", content.element(id("b0")).getAttribute("title"));
        assertEquals("Isaac", content.element(id("w0")).getAttribute("firstName"), "the writer's names were erased");
        assertEquals("Asimov", content.element(id("w0")).getAttribute("lastName"), "the writer's names were erased");
        assertEquals(List.of(id("b0")), content.element(id("lib")).references("stock"), "the library was emptied");
    }

    /** A project whose elements show derived features in their views, as a live EMF model's do. */
    private static final class Liveish implements Project {
        private final InMemoryProject d;

        Liveish(InMemoryProject d) {
            this.d = d;
        }

        private ModelElement view(ModelElement e) {
            return e == null ? null : new LiveishElement(e);
        }

        @Override public boolean contains(ModelElementId id) { return d.contains(id); }
        @Override public ModelElement element(ModelElementId id) { return view(d.element(id)); }
        @Override public ModelElement elementForReading(ModelElementId id) { return view(d.element(id)); }
        @Override public void addElement(ModelElement element) { d.addElement(element); }
        @Override public void removeElement(ModelElementId id) { d.removeElement(id); }
        @Override public Iterable<ModelElementId> elementIds() { return d.elementIds(); }
        @Override public long structuralVersion() { return d.structuralVersion(); }
        @Override public Project copy() { return d.copy(); }
    }

    /**
     * A writer's {@code name} is derived from its first and last names, and setting it sets them; a library's
     * {@code books} is its {@code stock}. Both appear in the views; neither is in the neutral content.
     */
    private static final class LiveishElement implements ModelElement {
        private final ModelElement e;

        LiveishElement(ModelElement e) {
            this.e = e;
        }

        private boolean isWriter() { return "Writer".equals(e.type()); }
        private boolean isLibrary() { return "Library".equals(e.type()); }

        @Override public ModelElementId id() { return e.id(); }
        @Override public String type() { return e.type(); }

        @Override
        public Object getAttribute(String feature) {
            if (isWriter() && feature.equals("name")) {
                return e.getAttribute("firstName") + " " + e.getAttribute("lastName");
            }
            return e.getAttribute(feature);
        }

        @Override
        public void setAttribute(String feature, Object value) {
            if (isWriter() && feature.equals("name")) {
                String[] parts = value == null ? new String[] {null, null} : String.valueOf(value).split(" ", 2);
                e.setAttribute("firstName", parts[0]);
                e.setAttribute("lastName", parts.length > 1 ? parts[1] : null);
                return;
            }
            e.setAttribute(feature, value);
        }

        @Override
        public Map<String, Object> attributes() {
            Map<String, Object> out = new LinkedHashMap<>(e.attributes());
            if (isWriter()) {
                out.put("name", getAttribute("name"));
            }
            return out;
        }

        @Override
        public List<ModelElementId> references(String feature) {
            return isLibrary() && feature.equals("books") ? e.references("stock") : e.references(feature);
        }

        @Override
        public Map<String, List<ModelElementId>> allReferences() {
            Map<String, List<ModelElementId>> out = new LinkedHashMap<>(e.allReferences());
            if (isLibrary()) {
                out.put("books", new ArrayList<>(e.references("stock")));
            }
            return out;
        }

        @Override public List<Object> attributeValues(String feature) { return e.attributeValues(feature); }
        @Override public Map<Object, MapValue> mapValues(String feature) { return e.mapValues(feature); }
        @Override public List<FeatureMapEntry> featureMap(String feature) { return e.featureMap(feature); }
        @Override public Map<String, Map<Object, MapValue>> allMaps() { return e.allMaps(); }
        @Override public Map<String, List<FeatureMapEntry>> allFeatureMaps() { return e.allFeatureMaps(); }
        @Override public Map<String, List<Object>> allMultiAttributes() { return e.allMultiAttributes(); }

        /** The neutral content: what a live element's deep copy holds, without the derived features. */
        @Override public ModelElement deepCopy() { return e.deepCopy(); }
    }
}
