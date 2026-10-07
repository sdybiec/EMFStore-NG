package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A parsed <b>Rubric</b> — Vellum's EMF-free JSON metamodel ({@code docs/design/rubric-metamodel-grammar.md}). A Rubric
 * declares the classes, features, enums, and datatypes an instance conforms to, so a consumer can resolve type/feature
 * <em>kinds</em> (ordered? containment? single?) that a raw instance leaves implicit — the feature-kind fidelity beyond
 * the value-inspection an {@code EmfJson}/plain-JSON lift does on its own. Built framework-neutral: no EMF, only plain
 * JSON (parsed by {@link RubricParser}).
 *
 * <p>The model mirrors the grammar one-to-one: a {@link Clazz} has supertypes and named {@link Feature}s; a feature is
 * an {@link Attribute} (datatype/enum-valued), a {@link Reference} (class-valued, optionally containment), or a
 * {@link FeatureMap} (ordered mixed content over named/wildcard {@link Member}s). Resolution across inheritance —
 * {@link #feature(String, String)}, {@link #effectiveFeatures(String)} — walks a class and all its supertypes.
 *
 * @param id         the metamodel's canonical id (its {@code $grammar} document's {@code id}); Vellum's {@code metamodelId()}
 * @param name       the short human name, or {@code null}
 * @param imports    alias → imported metamodel id (for {@code alias:Type} qualified references)
 * @param datatypes  custom datatype name → its definition
 * @param enums      enum name → its literals
 * @param classes    class name → its definition
 */
public record Rubric(String id, String name, Map<String, String> imports,
                     Map<String, Datatype> datatypes, Map<String, EnumType> enums,
                     Map<String, Clazz> classes) {

    /** The closed built-in datatype vocabulary; a bare type name resolving to none of these must be a declared type. */
    public static final List<String> BUILT_INS =
            List.of("string", "boolean", "int", "long", "float", "double", "decimal", "date", "bytes");

    /** A custom datatype: a built-in {@code base} plus an optional lexical {@code pattern} / {@code format} hint. */
    public record Datatype(String base, String pattern, String format) {}

    /** A closed enum: its ordered {@code literals}, and (object form) each literal's explicit integer value. */
    /**
     * A closed literal set. {@code literals} are the canonical names Vellum stores (matching what {@code EmfEnums}
     * persists, {@code EEnumLiteral.getName()}); {@code values} pins explicit integers where a consumer needs them;
     * {@code lexical} maps a literal to the <em>spelling used on the wire</em> when it differs from the name — Ecore's
     * third component, {@code EEnumLiteral.getLiteral()} (e.g. {@code TimeTrial} serialized as {@code time-trial}).
     *
     * <p>Without {@code lexical}, a document written in the serialized spelling is rejected by
     * {@code RubricValidator} and {@code RubricEditor} as "not a literal of enum" — which is the seam this form
     * exists to serve, and the reason it is a grammar fact rather than documentation.
     */
    public record EnumType(List<String> literals, Map<String, Integer> values, Map<String, String> lexical) {

        /** Whether {@code value} names a literal, by canonical name or by declared wire spelling. */
        public boolean accepts(Object value) {
            return nameOf(value) != null;
        }

        /**
         * The canonical literal name for {@code value} — itself if it is already a name, the literal it spells if it
         * is a declared wire spelling, else {@code null}. Names win over spellings, so a spelling that collides with
         * another literal's name never shadows it.
         */
        public String nameOf(Object value) {
            String s = String.valueOf(value);
            if (literals.contains(s)) {
                return s;
            }
            for (Map.Entry<String, String> e : lexical.entrySet()) {
                if (e.getValue().equals(s)) {
                    return e.getKey();
                }
            }
            return null;
        }

        /** The wire spelling for a literal — its declared {@code lexical} form, or the name itself. */
        public String spelling(String literal) {
            return lexical.getOrDefault(literal, literal);
        }
    }

    /**
     * A class: {@code abstract} flag, {@code superTypes} (multiple inheritance), an optional {@code idFeature} naming an
     * intrinsic-identity attribute, and its own (not inherited) {@code features}.
     */
    public record Clazz(String name, boolean isAbstract, List<String> superTypes, String idFeature,
                        Map<String, Feature> features) {}

    /** A feature — exactly one of attribute, reference, or feature map. */
    public sealed interface Feature permits Attribute, Reference, FeatureMap {
        String name();

        /** The per-feature conflict policy token ({@code ordered}/{@code unordered}/{@code keyed:…}/{@code join:…}), or {@code null}. */
        default String conflict() {
            return null;
        }
    }

    /**
     * A datatype/enum-valued attribute. {@code upper} is {@code -1} for unbounded ({@code "*"}). {@code unique} mirrors
     * EMF's {@code EAttribute.isUnique()}: a many-valued attribute is a <b>set</b> when {@code unique}, a <b>bag</b>
     * (the default) otherwise — the per-feature switch that opts an attribute into the set-union semantics references
     * always have (finding&nbsp;#4). It is meaningful only for a many-valued attribute.
     */
    public record Attribute(String name, String type, boolean many, boolean ordered, boolean required,
                            int lower, int upper, boolean unique, Object defaultValue, String conflict,
                            boolean isTransient, boolean readOnly)
            implements Feature {}

    /**
     * A class-valued reference; {@code containment} distinguishes ownership, {@code opposite} the inverse feature.
     *
     * <p>{@code collapseAcknowledged} carries the metamodel owner's {@code "collapse": "no"} declaration (ADR
     * 0018 §5-E): this reference's name is also containment on some other class, the owner has looked at what
     * the name-keyed policy will do with it, and accepts it. It changes no derived containment — the policy's
     * collapsed set is untouched — only whether {@code RubricContainmentPolicy.collapse} still calls the
     * collision dangerous.
     */
    public record Reference(String name, String type, boolean containment, boolean many, boolean ordered,
                            boolean required, int lower, int upper, String opposite, String conflict,
                            boolean isTransient, boolean readOnly, boolean collapseAcknowledged)
            implements Feature {}

    /** A feature map: an ordered heterogeneous sequence over named/wildcard {@link Member} channels. */
    public record FeatureMap(String name, Map<String, Member> members) implements Feature {
        @Override
        public String conflict() {
            return null; // a feature map is inherently ordered; no per-map conflict knob
        }
    }

    /** One channel of a feature map. */
    public sealed interface Member permits Member.Attr, Member.Ref, Member.Wildcard {
        /** A datatype channel. */
        record Attr(String type) implements Member {}
        /** An object channel (optionally containment). */
        record Ref(String type, boolean containment) implements Member {}
        /** An open-content channel admitting any type allowed by {@code constraint} ({@code ##local}/{@code ##other}/{@code ##any}). */
        record Wildcard(String constraint) implements Member {}
    }

    // --- resolution ----------------------------------------------------------------------------------------------

    /** The class named {@code className}, or empty. */
    public Optional<Clazz> clazz(String className) {
        return Optional.ofNullable(classes.get(className));
    }

    /** Whether {@code className} is a concrete (instantiable) class — declared and not abstract. */
    public boolean isConcrete(String className) {
        Clazz c = classes.get(className);
        return c != null && !c.isAbstract();
    }

    /**
     * The feature {@code featureName} on {@code className}, searched across the class and all its supertypes (the first
     * declaration wins). Empty when the class or feature is unknown.
     */
    public Optional<Feature> feature(String className, String featureName) {
        for (Clazz c : lineage(className)) {
            Feature f = c.features().get(featureName);
            if (f != null) {
                return Optional.of(f);
            }
        }
        return Optional.empty();
    }

    /**
     * Whether {@code className} is {@code superName} or a (transitive) subtype of it, following local supertypes.
     * Reflexive ({@code isKindOf(X, X)} is true). A qualified {@code alias:Type} supertype reached through
     * {@code imports} is not followed here — cross-metamodel subtyping is resolved by the caller with the imported
     * Rubric in hand.
     */
    public boolean isKindOf(String className, String superName) {
        if (className == null || superName == null) {
            return false;
        }
        for (Clazz c : lineage(className)) {
            if (c.name().equals(superName)) {
                return true;
            }
        }
        return false;
    }

    /** Every feature of {@code className} including inherited ones, in most-derived-first order (own before super). */
    public List<Feature> effectiveFeatures(String className) {
        List<Feature> out = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (Clazz c : lineage(className)) {
            for (Feature f : c.features().values()) {
                if (!seen.contains(f.name())) {
                    seen.add(f.name());
                    out.add(f);
                }
            }
        }
        return out;
    }

    /** The class and its supertypes, depth-first, deduplicated — the resolution order. Assumes an acyclic graph (the parser proves it). */
    private List<Clazz> lineage(String className) {
        List<Clazz> out = new ArrayList<>();
        collectLineage(className, out);
        return out;
    }

    private void collectLineage(String className, List<Clazz> out) {
        Clazz c = classes.get(className);
        if (c == null || out.contains(c)) {
            return;
        }
        out.add(c);
        for (String superType : c.superTypes()) {
            collectLineage(superType, out); // local supertypes only; a qualified alias:Type is resolved by the loader
        }
    }
}
