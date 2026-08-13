package com.humanfactor.emf.repository.clientkit.emf;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;

/**
 * Cheap, direct labels for reflective model elements. Produces the same "Type name" text an EMF.Edit
 * {@code ReflectiveItemProvider} would, but by reading a single attribute off the object — no item-provider adapter,
 * no {@code ComposedAdapterFactory} lookup, no per-element adapter attachment. That matters for a virtualized tree,
 * where a label is computed for every row scrolled into view; routing each through the full EMF.Edit machinery makes
 * fast scrolling of a large branch expensive.
 */
public final class ReflectiveLabels {

    private ReflectiveLabels() {
    }

    /** A label for {@code eo}: its type name, plus the value of a name-like string attribute when it has one. */
    public static String textOf(EObject eo) {
        EAttribute feature = labelFeature(eo.eClass());
        Object value = feature == null ? null : eo.eGet(feature);
        String type = eo.eClass().getName();
        if (value == null || value.toString().isBlank()) {
            return type;
        }
        return type + " " + value;
    }

    /**
     * The attribute to label an instance of {@code eClass} by: a name-like string attribute
     * ({@code name}/{@code title}/{@code label}/{@code id}) if present, else the first single-valued string
     * attribute, else none. Bounded by the class's attribute count — a metamodel constant.
     */
    private static EAttribute labelFeature(EClass eClass) {
        EAttribute firstString = null;
        for (EAttribute attribute : eClass.getEAllAttributes()) {
            if (attribute.isMany() || !isString(attribute)) {
                continue;
            }
            String name = attribute.getName();
            if ("name".equalsIgnoreCase(name) || "title".equalsIgnoreCase(name)
                    || "label".equalsIgnoreCase(name) || "id".equalsIgnoreCase(name)) {
                return attribute;
            }
            if (firstString == null) {
                firstString = attribute;
            }
        }
        return firstString;
    }

    private static boolean isString(EAttribute attribute) {
        return attribute.getEType() != null && attribute.getEType().getInstanceClass() == String.class;
    }
}
