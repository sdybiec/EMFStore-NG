package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;

/**
 * The workbench-wide {@link MetamodelRegistry} (M2; drill-down {@code vellum-rcp-emf-onboarding.md} §2): the single
 * registry the reflective editor resolves metamodels through and the Register-Metamodel action loads {@code .ecore}
 * files into. Generated metamodels resolve through its global-registry fallback for free; dynamic {@code .ecore}
 * metamodels become resolvable once registered here.
 */
public final class WorkbenchMetamodels {

    private static final MetamodelRegistry REGISTRY = new MetamodelRegistry();

    private WorkbenchMetamodels() {
    }

    public static MetamodelRegistry registry() {
        return REGISTRY;
    }
}
