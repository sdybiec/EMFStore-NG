package com.humanfactor.emf.repository.clientkit.jsonld.json;

/**
 * The Vellum↔plain-JSON binding (ADR 0009, {@code docs/design/jsonschema-binding-seam.md}): the three facts a schema
 * position must supply that raw JSON omits — <b>identity</b>, <b>type</b>, and the <b>attribute/​reference/​containment</b>
 * split — so a plain-JSON document can be lifted into an identity-bearing model. It is the JSON analogue of what
 * JSON-LD carries with {@code @id}/{@code @type}/{@code {"@id"}}; supplying it makes plain JSON first-class rather than
 * conditional.
 *
 * <p>{@link JsonLift} applies a binding to lift a plain JSON tree into a {@link
 * com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument}, which the existing
 * {@link com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping} then projects to a {@code Project} — the
 * concrete realization of "first-class plain JSON converges on a thin JSON-LD".
 */
public interface JsonBinding {

    /** The metamodel id (schema / ontology IRI) Vellum persists with the project. */
    String metamodelId();

    /** How the field {@code name} at position {@code at} maps. */
    Field field(String name, JsonPath at);

    /** A fixed type name for the object at {@code at} when no {@link Kind#TYPE} field supplies one, else {@code null}. */
    default String typeConstant(JsonPath at) {
        return null;
    }

    /** The field name identity is written into when lowering back to JSON, or {@code null} to omit it (positional). */
    default String idField(JsonPath at) {
        return null;
    }

    /** The field name the type is written into when lowering back to JSON, or {@code null} to omit it. */
    default String typeField(JsonPath at) {
        return null;
    }

    /** The role a JSON field plays in the model. */
    enum Kind {
        /** The field's value is the object's stable identity (its {@code @id}). */
        ID,
        /** The field's value is the object's type name (its {@code @type}). */
        TYPE,
        /** A datatype attribute (a scalar, or a JSON array of scalars). */
        ATTRIBUTE,
        /** A cross-reference: the field's value is another object's id (a scalar, or an array of ids). */
        REFERENCE,
        /** A contained child: the field's value is a nested object (or an array of nested objects). */
        CONTAINMENT
    }

    /** A field's role, plus the declared reference target type name for a {@link Kind#REFERENCE} (else {@code null}). */
    record Field(Kind kind, String referenceTargetType) {
        public static Field of(Kind kind) {
            return new Field(kind, null);
        }
    }
}
