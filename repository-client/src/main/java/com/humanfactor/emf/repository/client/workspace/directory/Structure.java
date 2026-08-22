package com.humanfactor.emf.repository.client.workspace.directory;

import com.humanfactor.emf.repository.model.ModelElementId;

/** Reserved-structure vocabulary — EMF-free constants (spec §6.1). */
public final class Structure {
    private Structure() {}

    /** The well-known singleton root folder id (spec §6.1). */
    public static final ModelElementId STRUCTURE_ROOT = ModelElementId.fromString("structure:root");

    public static final String NAME = "name";
    public static final String CONTAINER = "container";
    public static final String CONTENTS = "contents";
    public static final String ROOT = "root";
    public static final String METAMODEL_NS_URI = "metamodelNsUri";
    /**
     * The model's metamodel-neutral <b>content-type</b> (ADR 0014) — the schema identity in
     * {@code scheme:identifier;params} form (EMF: {@code emf:<nsURI>}). Generalizes {@link #METAMODEL_NS_URI}, which is
     * still written alongside it during the transition; a reader prefers this and falls back to the nsURI (as
     * {@code emf:}) for a model shared before this attribute existed.
     */
    public static final String CONTENT_TYPE = "contentType";
    public static final String SCHEMA_VERSION = "schemaVersion";
}
