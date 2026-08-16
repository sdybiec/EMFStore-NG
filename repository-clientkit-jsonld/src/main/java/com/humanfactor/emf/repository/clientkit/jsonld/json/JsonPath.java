package com.humanfactor.emf.repository.clientkit.jsonld.json;

import java.util.ArrayList;
import java.util.List;

/**
 * A position in a plain-JSON document — the sequence of field names / array indices from the root — passed to a
 * {@link JsonBinding} so a binding can answer per schema position, not merely per field name. A name-based binding
 * ignores it; a schema-annotation or profile binding can key on the full path.
 */
public final class JsonPath {

    private static final JsonPath ROOT = new JsonPath(List.of());

    private final List<String> segments;

    private JsonPath(List<String> segments) {
        this.segments = segments;
    }

    public static JsonPath root() {
        return ROOT;
    }

    /** This path extended by a field name. */
    public JsonPath field(String name) {
        List<String> next = new ArrayList<>(segments);
        next.add(name);
        return new JsonPath(next);
    }

    /** This path extended by an array index. */
    public JsonPath index(int i) {
        return field("[" + i + "]");
    }

    /** The last segment (the current field name or index), or {@code ""} at the root. */
    public String leaf() {
        return segments.isEmpty() ? "" : segments.get(segments.size() - 1);
    }

    public List<String> segments() {
        return List.copyOf(segments);
    }

    @Override
    public String toString() {
        return "/" + String.join("/", segments);
    }
}
