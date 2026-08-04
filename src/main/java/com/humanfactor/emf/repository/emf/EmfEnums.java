package com.humanfactor.emf.repository.emf;

import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EStructuralFeature;

/**
 * Enum ↔ literal-name conversion at the EMF boundary. The metamodel-agnostic operation / wire layer is
 * kept EMF-free, so an {@code EEnum}-typed attribute (e.g. a {@code Book}'s {@code BookCategory}) must
 * travel as its literal <em>name</em> — a plain {@code String} the core and {@code WireCodec} already
 * handle. This converts an EMF enum value to that name when an {@link org.eclipse.emf.ecore.EObject} is
 * read, and back to the {@link EEnumLiteral}'s instance when one is written (a raw {@code eSet} of a
 * String onto an enum feature would fail the type check). Non-enum values pass through untouched.
 */
final class EmfEnums {

    /** EMF value → storable: an enum literal becomes its name; everything else is returned unchanged. */
    static Object toStorable(EStructuralFeature feature, Object value) {
        if (value instanceof Enumerator enumerator && isEnum(feature)) {
            return enumerator.getName();
        }
        return value;
    }

    /** Storable → EMF value: a name on an enum feature becomes the {@link EEnumLiteral}'s instance. */
    static Object toEmf(EStructuralFeature feature, Object value) {
        if (value instanceof String name && isEnum(feature)) {
            EEnumLiteral literal = ((EEnum) feature.getEType()).getEEnumLiteral(name);
            if (literal != null) {
                return literal.getInstance();
            }
        }
        return value;
    }

    private static boolean isEnum(EStructuralFeature feature) {
        return feature instanceof EAttribute && feature.getEType() instanceof EEnum;
    }

    private EmfEnums() {
    }
}
