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
    public static final String SCHEMA_VERSION = "schemaVersion";
}
