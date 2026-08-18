package com.humanfactor.emf.repository.clientkit.mapping;

/**
 * A distributable serialization of one metamodel's <em>definition</em> (ADR 0008/0011) — the bytes a
 * {@link MetamodelBinding} can publish to the server (Option&nbsp;B catalog/attachment) and a peer can fetch to
 * reconstruct the binding on checkout. Framework-neutral: {@code format} names the encoding (e.g. {@link #ECORE} for
 * EMF's {@code .ecore}) so a {@link MetamodelBindingProvider} can recognize what it can parse, and the neutral kit
 * carries the bytes opaquely.
 *
 * @param metamodelId the canonical metamodel id these bytes define (the {@link ModelMapper#metamodelId()})
 * @param format      the byte encoding (e.g. {@link #ECORE}); a provider binds only formats it understands
 * @param bytes       the serialized metamodel definition
 */
public record MetamodelArtifact(String metamodelId, String format, byte[] bytes) {

    /** EMF Ecore serialization (an {@code .ecore} bundle produced by {@code EmfMetamodels.toEcoreBundle}). */
    public static final String ECORE = "ecore";

    /** A Rubric metamodel — Vellum's EMF-free JSON metamodel ({@code docs/design/rubric-metamodel-grammar.md}). */
    public static final String RUBRIC_JSON = "rubric-json";
}
