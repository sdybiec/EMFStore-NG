package com.vellum.workbench.tests.byextension;

import org.eclipse.emf.ecore.EPackage;

/**
 * The package of the by-extension fixture: a namespace this bundle registers through
 * {@code org.eclipse.emf.ecore.generated_package}, and that no content type declares, so the only editor for it is
 * the one this bundle's {@code plugin.xml} declares with {@code extensions=} — EMF's layout for a genmodel that names
 * no content type, all in one plug-in.
 *
 * <p>Shaped as EMF generates a package interface, because the registry's descriptor reads {@code eINSTANCE}.
 */
public interface ByExtensionPackage extends EPackage {

    /** The namespace. */
    String eNS_URI = "urn:vellum:test:declared-by-extension";

    /** The singleton the registry reads. */
    ByExtensionPackage eINSTANCE = ByExtensionPackageImpl.create();
}
