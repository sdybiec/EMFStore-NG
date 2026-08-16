package com.humanfactor.emf.repository.clientkit.jsonld.json;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A {@link JsonBinding} configured by hand, keyed by field name (ADR 0009). Names a project's id field, its type field
 * or a constant type, and which fields are references or contained children; everything else is a datatype attribute.
 * This is the house-JSON path — annotate the binding, change no data — and the most directly testable binding source.
 *
 * <pre>{@code
 * JsonBinding b = ExplicitBinding.builder("http://example.org/library")
 *         .id("id").typeField("kind")
 *         .reference("authorId", "Person")
 *         .containment("chapters")
 *         .build();
 * }</pre>
 */
public final class ExplicitBinding implements JsonBinding {

    private final String metamodelId;
    private final Map<String, Field> byName;
    private final String typeConstant;
    private final String idField;
    private final String typeField;

    private ExplicitBinding(String metamodelId, Map<String, Field> byName, String typeConstant,
                            String idField, String typeField) {
        this.metamodelId = metamodelId;
        this.byName = byName;
        this.typeConstant = typeConstant;
        this.idField = idField;
        this.typeField = typeField;
    }

    public static Builder builder(String metamodelId) {
        return new Builder(metamodelId);
    }

    @Override
    public String metamodelId() {
        return metamodelId;
    }

    @Override
    public Field field(String name, JsonPath at) {
        return byName.getOrDefault(name, Field.of(Kind.ATTRIBUTE)); // unlisted fields are datatype attributes
    }

    @Override
    public String typeConstant(JsonPath at) {
        return typeConstant;
    }

    @Override
    public String idField(JsonPath at) {
        return idField;
    }

    @Override
    public String typeField(JsonPath at) {
        return typeField;
    }

    /** Declarative builder; an unlisted field defaults to {@link Kind#ATTRIBUTE}. */
    public static final class Builder {
        private final String metamodelId;
        private final Map<String, Field> byName = new HashMap<>();
        private String typeConstant;
        private String idField;
        private String typeField;

        private Builder(String metamodelId) {
            this.metamodelId = Objects.requireNonNull(metamodelId, "metamodelId");
        }

        /** The field whose value is each object's stable id. */
        public Builder id(String field) {
            byName.put(field, Field.of(Kind.ID));
            this.idField = field;
            return this;
        }

        /** The field whose value is each object's type name (a tagged-union discriminator). */
        public Builder typeField(String field) {
            byName.put(field, Field.of(Kind.TYPE));
            this.typeField = field;
            return this;
        }

        /** A fixed type for every object (when the type is not carried in the data). */
        public Builder typeConstant(String type) {
            this.typeConstant = type;
            return this;
        }

        /** A field holding another object's id (or an array of ids); {@code targetType} is advisory. */
        public Builder reference(String field, String targetType) {
            byName.put(field, new Field(Kind.REFERENCE, targetType));
            return this;
        }

        /** A field holding a nested object (or an array of nested objects) owned by this one. */
        public Builder containment(String field) {
            byName.put(field, Field.of(Kind.CONTAINMENT));
            return this;
        }

        public ExplicitBinding build() {
            return new ExplicitBinding(metamodelId, Map.copyOf(byName), typeConstant, idField, typeField);
        }
    }
}
