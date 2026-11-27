package com.vellum.workbench.tests.byextension;

import org.eclipse.emf.ecore.impl.EPackageImpl;

/** A package with nothing in it but its names; a subclass of {@link EPackageImpl}, as a generated package is. */
final class ByExtensionPackageImpl extends EPackageImpl implements ByExtensionPackage {

    private ByExtensionPackageImpl() {
    }

    static ByExtensionPackage create() {
        ByExtensionPackageImpl created = new ByExtensionPackageImpl();
        created.setName("byextension");
        created.setNsPrefix("byextension");
        created.setNsURI(eNS_URI);
        return created;
    }
}
