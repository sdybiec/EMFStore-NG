package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.transport.Json;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.ENamedElement;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.ETypedElement;
import org.eclipse.emf.ecore.util.EcoreUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Converts an Ecore {@link EPackage} into a Rubric document, and reports precisely what it could not carry.
 *
 * <h2>Why this exists as code rather than a one-off script</h2>
 *
 * <p>A production metamodel was converted by hand once, and the result silently changed merge behaviour. The cause is
 * a <b>default inversion</b> that no amount of care survives repeating by hand: EMF's {@code EAttribute.isUnique()}
 * defaults to <b>{@code true}</b>, while Vellum's {@code MultiAttributeOperation.unique} — and so a Rubric attribute —
 * defaults to <b>{@code false}</b> (a bag). An Ecore that says nothing about uniqueness therefore means "set", and a
 * Rubric that says nothing means "bag". A converter that passes the flag through, or omits it when the Ecore omits it,
 * turns every many-valued attribute from a set into a bag: two users adding the same value converge on one occurrence
 * through the EMF binding and two through the Rubric binding, from one metamodel.
 *
 * <p>So {@link #convert} <b>reads {@code isUnique()} and emits it explicitly</b> on every many-valued attribute, which
 * is the whole point of Option D in {@code docs/design/rubric-emf-fidelity.md}. The uniqueness of a single-valued
 * attribute is inert in both systems and is not emitted — Ecore files in the wild carry {@code unique="false"} there
 * as serialization noise.
 *
 * <h2>The fidelity report</h2>
 *
 * <p>Everything Ecore can say that Rubric deliberately does not carry is named in a {@link Report}, per construct and
 * per site, rather than dropped in silence. A conversion that loses something the reader cares about should say so at
 * conversion time, which is the only moment anyone is looking.
 */
public final class EcoreToRubric {

    private EcoreToRubric() {
    }

    /** Datatype libraries every Ecore may reference without importing: Ecore's own, and the XSD type library. */
    private static final java.util.Set<String> PLATFORM_TYPE_NAMESPACES = java.util.Set.of(
            "http://www.eclipse.org/emf/2002/Ecore",
            "http://www.eclipse.org/emf/2003/XMLType");

    /** One Ecore construct the Rubric does not carry, and why. */
    public record Dropped(String construct, String where, String why) {
        @Override
        public String toString() {
            return construct + " at " + where + " — " + why;
        }
    }

    /** What the conversion carried, and what it did not. */
    public record Report(int classes, int enums, int datatypes, int features, int emittedFeatures,
                         List<Dropped> dropped) {

        /** Features present in the Ecore that produced no Rubric feature. */
        public int droppedFeatures() {
            return features - emittedFeatures;
        }

        /** A human-readable summary, grouped by construct, for printing at conversion time. */
        public String render() {
            StringBuilder out = new StringBuilder();
            out.append("Rubric conversion: ").append(classes).append(" classes, ").append(enums).append(" enums, ")
                    .append(datatypes).append(" datatypes, ").append(emittedFeatures).append('/').append(features)
                    .append(" features emitted\n");
            if (dropped.isEmpty()) {
                out.append("  nothing dropped — the metamodel is fully expressible as a Rubric\n");
                return out.toString();
            }
            Map<String, List<Dropped>> byConstruct = new LinkedHashMap<>();
            for (Dropped d : dropped) {
                byConstruct.computeIfAbsent(d.construct(), k -> new ArrayList<>()).add(d);
            }
            out.append("  not carried:\n");
            byConstruct.forEach((construct, items) -> {
                out.append("    ").append(construct).append(" × ").append(items.size())
                        .append(" — ").append(items.get(0).why()).append('\n');
                for (Dropped d : items) {
                    out.append("        ").append(d.where()).append('\n');
                }
            });
            return out.toString();
        }
    }

    /** A converted metamodel: the Rubric document, and what the conversion could not carry. */
    public record Result(String json, Report report) {
    }

    /**
     * Converts one package. {@code imports} maps an alias to the {@code nsURI} of an external package this one
     * inherits from or references; supertypes and types in those packages are written {@code alias:Type}.
     */
    public static Result convert(EPackage pkg, Map<String, String> imports) {
        List<Dropped> dropped = new ArrayList<>();
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("$grammar", "vellum/rubric/1");
        doc.put("id", pkg.getNsURI());
        doc.put("name", pkg.getName());
        if (!imports.isEmpty()) {
            doc.put("imports", new LinkedHashMap<>(imports));
        }

        Map<String, String> aliasByUri = new LinkedHashMap<>();
        imports.forEach((alias, uri) -> aliasByUri.put(uri, alias));

        Map<String, Object> datatypes = new LinkedHashMap<>();
        Map<String, Object> enums = new LinkedHashMap<>();
        Map<String, Object> classes = new LinkedHashMap<>();
        int features = 0;
        int emitted = 0;

        for (EClassifier classifier : pkg.getEClassifiers()) {
            if (classifier instanceof EEnum e) {
                enums.put(e.getName(), enumOf(e));
            } else if (classifier instanceof EClass c) {
                Map<String, Object> cls = new LinkedHashMap<>();
                if (c.isAbstract() || c.isInterface()) {
                    cls.put("abstract", true);
                }
                if (c.isInterface() && !c.isAbstract()) {
                    dropped.add(new Dropped("interface", c.getName(),
                            "Rubric has one non-instantiable kind; an interface is emitted as abstract"));
                }
                List<String> supers = new ArrayList<>();
                for (EClass s : c.getESuperTypes()) {
                    String ref = superTypeRef(s, pkg, aliasByUri, dropped, c.getName());
                    if (ref != null) {
                        supers.add(ref);
                    }
                }
                if (!supers.isEmpty()) {
                    cls.put("superTypes", supers);
                }
                Map<String, Object> feats = new LinkedHashMap<>();
                for (EStructuralFeature f : c.getEStructuralFeatures()) {
                    features++;
                    String site = c.getName() + "." + f.getName();
                    Map<String, Object> emittedFeature = feature(f, pkg, aliasByUri, dropped, site);
                    if (emittedFeature != null) {
                        feats.put(f.getName(), emittedFeature);
                        emitted++;
                    }
                }
                if (!feats.isEmpty()) {
                    cls.put("features", feats);
                }
                classes.put(c.getName(), cls);
                c.getEOperations().forEach(op -> dropped.add(new Dropped("EOperation",
                        c.getName() + "." + op.getName(), "behaviour, not versionable structure")));
            } else if (classifier instanceof EDataType d) {
                datatypes.put(d.getName(), datatypeOf(d));
            }
            annotations(classifier, classifier.getName(), dropped);
        }

        if (!datatypes.isEmpty()) {
            doc.put("datatypes", datatypes);
        }
        if (!enums.isEmpty()) {
            doc.put("enums", enums);
        }
        doc.put("classes", classes);
        Report report = new Report(classes.size(), enums.size(), datatypes.size(), features, emitted, List.copyOf(dropped));
        return new Result(Json.write(doc), report);
    }

    /** Converts a package with no external imports. */
    public static Result convert(EPackage pkg) {
        return convert(pkg, Map.of());
    }

    // ---- features ---------------------------------------------------------------------------------------------------

    /** @return the feature body, or {@code null} when the feature is not versionable structure at all. */
    private static Map<String, Object> feature(EStructuralFeature f, EPackage pkg, Map<String, String> aliasByUri,
                                               List<Dropped> dropped, String site) {
        if (f.isDerived() || f.isVolatile()) {
            dropped.add(new Dropped("derived/volatile feature", site, "computed, not stored — nothing to version"));
            return null;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        boolean many = f.isMany();

        if (f instanceof EAttribute a) {
            body.put("attr", typeRef(a.getEType(), pkg, aliasByUri, dropped, site));
            if (a.isUnsettable()) {
                dropped.add(new Dropped("unsettable", site,
                        "Rubric has no third state between set-to-null and unset (the one open expressiveness gap)"));
            }
        } else {
            EReference r = (EReference) f;
            body.put("ref", typeRef(r.getEType(), pkg, aliasByUri, dropped, site));
            if (r.isContainment()) {
                body.put("containment", true);
            }
            if (r.getEOpposite() != null) {
                body.put("opposite", r.getEOpposite().getName());
            }
        }

        if (many) {
            body.put("many", true);
        }
        multiplicity(f, body, many);
        if (!f.isOrdered() && many) {
            body.put("ordered", false);
        }

        if (f instanceof EAttribute a && many) {
            // The inversion this converter exists for: EMF defaults isUnique() true, Rubric defaults false. Emit it
            // explicitly rather than passing through the Ecore's silence, which would mean the opposite thing.
            body.put("unique", a.isUnique());
        }
        if (f instanceof EAttribute a && a.getDefaultValueLiteral() != null) {
            body.put("default", a.getDefaultValueLiteral());
        }
        if (f instanceof EReference r && !r.getEKeys().isEmpty()) {
            body.put("conflict", "keyed:" + r.getEKeys().get(0).getName());
            if (r.getEKeys().size() > 1) {
                dropped.add(new Dropped("compound eKeys", site,
                        "Rubric keys a list by one attribute; only the first key is carried"));
            }
        }
        if (f.isTransient()) {
            body.put("transient", true);
        }
        if (!f.isChangeable()) {
            body.put("readOnly", true);
        }
        annotations(f, site, dropped);
        return body;
    }

    private static void multiplicity(ETypedElement f, Map<String, Object> body, boolean many) {
        int lower = f.getLowerBound();
        int upper = f.getUpperBound();
        boolean finiteUpper = upper > 1;
        if (lower > 1 || finiteUpper) {
            body.put("bounds", List.of(lower, upper));
        } else if (lower == 1 && !many) {
            body.put("required", true);
        } else if (lower == 1) {
            body.put("bounds", List.of(1, upper));
        }
    }

    // ---- classifiers ------------------------------------------------------------------------------------------------

    /**
     * An enum. A literal whose serialized spelling differs from its name gets the long form, so the wire form the
     * Ecore declares survives — without it a document written in that spelling fails Rubric validation.
     */
    private static Object enumOf(EEnum e) {
        boolean plain = true;
        for (EEnumLiteral lit : e.getELiterals()) {
            if (lit.getValue() != 0 || !lit.getLiteral().equals(lit.getName())) {
                plain = false;
                break;
            }
        }
        if (plain) {
            return e.getELiterals().stream().map(EEnumLiteral::getName).toList();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (EEnumLiteral lit : e.getELiterals()) {
            boolean spelled = !lit.getLiteral().equals(lit.getName());
            if (!spelled) {
                out.put(lit.getName(), lit.getValue());
                continue;
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("value", lit.getValue());
            body.put("lexical", lit.getLiteral());
            out.put(lit.getName(), body);
        }
        return out;
    }

    /** A custom datatype, reduced to a Rubric base (plus a format where the instance class implies one). */
    private static Map<String, Object> datatypeOf(EDataType d) {
        Map<String, Object> body = new LinkedHashMap<>();
        String instance = d.getInstanceClassName() == null ? "" : d.getInstanceClassName();
        body.put("base", switch (instance) {
            case "java.math.BigDecimal", "java.math.BigInteger" -> "decimal";
            case "java.util.Date", "javax.xml.datatype.XMLGregorianCalendar" -> "date";
            case "boolean", "java.lang.Boolean" -> "boolean";
            case "int", "java.lang.Integer", "long", "java.lang.Long", "short", "java.lang.Short" -> "int";
            case "float", "java.lang.Float", "double", "java.lang.Double" -> "decimal";
            default -> "string";
        });
        return body;
    }

    // ---- shared -----------------------------------------------------------------------------------------------------

    /**
     * A supertype reference, or {@code null} when it cannot be named. A supertype has no sensible fallback — the
     * datatype fallback {@link #typeRef} uses would emit a class extending {@code string}, which is not a Rubric —
     * so an unresolvable one is reported and omitted, leaving a document that at least parses.
     */
    private static String superTypeRef(EClass type, EPackage pkg, Map<String, String> aliasByUri,
                                       List<Dropped> dropped, String owner) {
        if (type.eIsProxy() || type.getName() == null) {
            dropped.add(new Dropped("unresolved supertype", owner,
                    "the referenced metamodel is not in the ResourceSet (" + EcoreUtil.getURI(type)
                            + "); the inheritance edge is lost"));
            return null;
        }
        EPackage ownerPkg = type.getEPackage();
        if (ownerPkg == null || ownerPkg == pkg) {
            return type.getName();
        }
        String alias = aliasByUri.get(ownerPkg.getNsURI());
        if (alias != null) {
            return alias + ":" + type.getName();
        }
        dropped.add(new Dropped("unimported supertype", owner,
                "'" + type.getName() + "' is in " + ownerPkg.getNsURI() + ", which no import alias covers"));
        return null;
    }

    private static String typeRef(EClassifier type, EPackage pkg, Map<String, String> aliasByUri,
                                  List<Dropped> dropped, String site) {
        if (type == null) {
            return "string";
        }
        if (type.eIsProxy() || type.getName() == null) {
            // An unresolved cross-document reference: the referenced .ecore was not loaded into the ResourceSet, so
            // EMF hands back a proxy whose name is null. Report it rather than guessing — and never switch on it.
            dropped.add(new Dropped("unresolved type reference", site,
                    "the referenced metamodel is not in the ResourceSet (" + EcoreUtil.getURI(type)
                            + "); load it alongside, or the conversion cannot know what this type is"));
            return "string";
        }
        EPackage owner = type.getEPackage();
        if (owner == null || owner == pkg) {
            return builtIn(type);
        }
        String alias = aliasByUri.get(owner.getNsURI());
        if (alias != null) {
            return alias + ":" + type.getName();
        }
        String mapped = builtIn(type);
        if (PLATFORM_TYPE_NAMESPACES.contains(owner.getNsURI())) {
            // A platform datatype library. Recognise it by NAMESPACE, not by an enumerated name list: these
            // libraries are large (XMLType alone has ~50 types) and a name this converter has not heard of would
            // otherwise be emitted as a package-local type the Rubric never declares — an invalid document. Falling
            // back to a string, and saying so, is always parseable.
            if (mapped.equals(type.getName())) {
                dropped.add(new Dropped("unmapped platform datatype", site,
                        "'" + type.getName() + "' (" + owner.getNsURI() + ") has no Rubric built-in; "
                                + "carried as a string"));
                return "string";
            }
            return mapped;
        }
        dropped.add(new Dropped("unimported external type", site,
                "type '" + type.getName() + "' is in " + owner.getNsURI() + ", which no import alias covers"));
        return mapped.equals(type.getName()) ? "string" : mapped;
    }

    /**
     * Maps a platform datatype onto Rubric's built-in vocabulary; returns the classifier's own name otherwise (a
     * datatype or enum declared by the package itself).
     *
     * <p>Two libraries appear in the wild and both must be covered: Ecore's own {@code E}-prefixed types, and the
     * XSD library at {@code http://www.eclipse.org/emf/2003/XMLType}, whose names carry no prefix ({@code String},
     * {@code Int}, …). A metamodel generated from XML Schema uses the latter throughout — 38 attributes in the
     * metamodel this converter was built against — and treating {@code String} as a package-local type produces a
     * Rubric that references a datatype it never declares.
     */
    private static String builtIn(EClassifier type) {
        return switch (type.getName()) {
            case "EString", "EChar", "ECharacterObject", "String", "Name", "NCName", "Token", "AnyURI" -> "string";
            case "EBoolean", "EBooleanObject", "Boolean" -> "boolean";
            case "EInt", "EIntegerObject", "ELong", "ELongObject", "EShort", "EShortObject",
                 "EBigInteger", "EByte", "EByteObject",
                 "Int", "Integer", "Long", "Short", "Byte", "UnsignedInt", "UnsignedShort" -> "int";
            case "EDouble", "EDoubleObject", "EFloat", "EFloatObject", "EBigDecimal",
                 "Double", "Float", "Decimal" -> "decimal";
            case "EDate", "Date", "DateTime" -> "date";
            default -> type.getName();
        };
    }

    private static void annotations(ENamedElement element, String site, List<Dropped> dropped) {
        element.getEAnnotations().forEach(a -> dropped.add(new Dropped("EAnnotation", site,
                "tool-specific directive (" + a.getSource() + "), not a fact about the model")));
    }
}
