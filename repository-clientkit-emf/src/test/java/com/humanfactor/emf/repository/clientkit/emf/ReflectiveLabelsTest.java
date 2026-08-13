package com.humanfactor.emf.repository.clientkit.emf;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link ReflectiveLabels#textOf} — the cheap, direct label the virtualized tree uses instead of routing every
 * visible row through the EMF.Edit item-provider machinery. It reads a single name-like attribute off the object.
 */
class ReflectiveLabelsTest {

    @Test
    void labelsByANameAttribute() {
        EObject writer = writer("name", "id");
        writer.eSet(feature(writer, "name"), "Jacob Grimm");
        assertEquals("Writer Jacob Grimm", ReflectiveLabels.textOf(writer));
    }

    @Test
    void prefersNameOverAnotherStringAttribute() {
        EObject writer = writer("bio", "name"); // bio first, name second — name must win
        writer.eSet(feature(writer, "bio"), "a biography");
        writer.eSet(feature(writer, "name"), "Hans Andersen");
        assertEquals("Writer Hans Andersen", ReflectiveLabels.textOf(writer));
    }

    @Test
    void fallsBackToTheTypeNameWhenThereIsNoLabelValue() {
        EObject writer = writer("name");
        assertEquals("Writer", ReflectiveLabels.textOf(writer), "no name set → just the type");
    }

    @Test
    void usesTheFirstStringAttributeWhenNoneIsNameLike() {
        EObject writer = writer("summary");
        writer.eSet(feature(writer, "summary"), "hello");
        assertEquals("Writer hello", ReflectiveLabels.textOf(writer));
    }

    // ---- fixture ---------------------------------------------------------------

    private EObject writer(String... stringAttributes) {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EClass writer = f.createEClass();
        writer.setName("Writer");
        for (String name : stringAttributes) {
            EAttribute a = f.createEAttribute();
            a.setName(name);
            a.setEType(EcorePackage.Literals.ESTRING);
            writer.getEStructuralFeatures().add(a);
        }
        EPackage pkg = f.createEPackage();
        pkg.setName("lib");
        pkg.setNsPrefix("lib");
        pkg.setNsURI("http://example.com/lib/1.0.0");
        pkg.getEClassifiers().add(writer);
        return EcoreUtil.create(writer);
    }

    private EAttribute feature(EObject eo, String name) {
        return (EAttribute) eo.eClass().getEStructuralFeature(name);
    }
}
