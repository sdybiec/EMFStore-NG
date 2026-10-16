package com.humanfactor.emf.repository.clientkit.emf;

import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EStructuralFeature;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Set;

/**
 * Datatype-value conversion at the EMF boundary. The metamodel-agnostic operation / wire layer is kept
 * EMF-free, so an attribute (or a map cell) value must travel as something the core and {@code WireCodec}
 * already carry — a scalar or a {@link String}. This class maps an {@link org.eclipse.emf.ecore.EObject}'s
 * datatype value to that storable form when one is read, and back to the EMF instance when one is written.
 * Two kinds need help; everything else passes through untouched:
 *
 * <ul>
 *   <li><b>Enums</b> — an {@code EEnum}-typed value (e.g. a {@code Book}'s {@code BookCategory}) travels as
 *       its literal <em>name</em> and returns as the {@link EEnumLiteral}'s instance (a raw {@code eSet} of a
 *       String onto an enum feature would fail the type check).</li>
 *   <li><b>Custom datatypes</b> — a datatype whose value is not a {@linkplain #isNativeScalar native scalar}
 *       (a custom value class, an {@code EObject}-valued {@code EDataType}, {@code EDate}, {@code EByteArray},
 *       …) travels as its EMF <em>factory string</em> ({@code EFactory.convertToString}) and returns via
 *       {@code EFactory.createFromString}. This is the same string form XMI persists, so the value round-trips
 *       through the codec-owned formats without a class-shape-coupled Java-serialization escape. The metamodel
 *       supplies the factory, so an EObject-valued datatype round-trips exactly when its factory can.</li>
 * </ul>
 */
public final class EmfEnums {

    /** Datatype instance classes the core carries losslessly on their own — never factory-converted. */
    private static final Set<Class<?>> NATIVE_SCALARS = Set.of(
            String.class, Boolean.class, Byte.class, Short.class, Integer.class,
            Long.class, Float.class, Double.class, Character.class, BigInteger.class, BigDecimal.class);

    /** EMF value → storable: enum literal → its name; a custom-datatype value → its factory string; else unchanged. */
    static Object toStorable(EStructuralFeature feature, Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Enumerator enumerator && isEnum(feature)) {
            return enumerator.getName();
        }
        EDataType custom = customDataType(feature);
        if (custom != null) {
            return custom.getEPackage().getEFactoryInstance().convertToString(custom, value);
        }
        return value;
    }

    /** Storable → EMF value: a name on an enum feature → the literal's instance; a factory string → its value. */
    static Object toEmf(EStructuralFeature feature, Object value) {
        if (value instanceof String name && isEnum(feature)) {
            EEnumLiteral literal = ((EEnum) feature.getEType()).getEEnumLiteral(name);
            if (literal != null) {
                return literal.getInstance();
            }
        }
        if (value instanceof String string) {
            EDataType custom = customDataType(feature);
            if (custom != null) {
                return custom.getEPackage().getEFactoryInstance().createFromString(custom, string);
            }
        }
        return value;
    }

    private static boolean isEnum(EStructuralFeature feature) {
        return feature instanceof EAttribute && feature.getEType() instanceof EEnum;
    }

    /**
     * The {@link EDataType} of {@code feature} when it is an attribute whose value needs factory conversion —
     * a non-enum datatype that is not a {@linkplain #isNativeScalar native scalar}; otherwise {@code null}.
     */
    private static EDataType customDataType(EStructuralFeature feature) {
        return feature instanceof EAttribute
                && feature.getEType() instanceof EDataType dt
                && !(dt instanceof EEnum)
                && !isNativeScalar(dt)
                ? dt : null;
    }

    /** True if the datatype's values are a JDK scalar the core stores directly (String, boxed/primitive number, …). */
    public static boolean isNativeScalar(EDataType dt) {
        Class<?> instanceClass = dt.getInstanceClass();
        return instanceClass != null && (instanceClass.isPrimitive() || NATIVE_SCALARS.contains(instanceClass));
    }

    private EmfEnums() {
    }
}
