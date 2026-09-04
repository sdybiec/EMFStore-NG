package com.humanfactor.emf.repository.clientkit.emf;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;

/** Hand-built Ecore packages for cases the production metamodels do not happen to contain. */
final class EcoreFixtures {

    private EcoreFixtures() {
    }

    /** A one-class package: {@code className} with a single String attribute, in its own namespace. */
    static EPackage packageNamed(String name, String nsUri, String className, String attributeName) {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName(name);
        pkg.setNsURI(nsUri);
        pkg.setNsPrefix(name);

        EClass type = f.createEClass();
        type.setName(className);
        EAttribute attribute = f.createEAttribute();
        attribute.setName(attributeName);
        attribute.setEType(EcorePackage.eINSTANCE.getEString());
        type.getEStructuralFeatures().add(attribute);
        pkg.getEClassifiers().add(type);
        return pkg;
    }

    /**
     * A package with both a defaulted many-valued attribute (EMF's {@code isUnique()} is {@code true}, so a set) and
     * an explicitly non-unique one (a bag). The production metamodels contain only the first kind, so without this
     * the converter could pass its uniqueness test by writing {@code true} unconditionally.
     */
    static EPackage packageWithManyValuedAttributes() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("fixture");
        pkg.setNsURI("https://example.org/metamodels/fixture/1");
        pkg.setNsPrefix("fixture");

        EClass thing = f.createEClass();
        thing.setName("Thing");

        EAttribute labels = f.createEAttribute();
        labels.setName("labels");
        labels.setEType(EcorePackage.eINSTANCE.getEString());
        labels.setUpperBound(-1);
        // isUnique() is left at EMF's default (true) — a set, and the case a converter silently turns into a bag.

        EAttribute tags = f.createEAttribute();
        tags.setName("tags");
        tags.setEType(EcorePackage.eINSTANCE.getEString());
        tags.setUpperBound(-1);
        tags.setUnique(false); // a bag, and it must stay one

        thing.getEStructuralFeatures().add(labels);
        thing.getEStructuralFeatures().add(tags);
        pkg.getEClassifiers().add(thing);
        return pkg;
    }
}
