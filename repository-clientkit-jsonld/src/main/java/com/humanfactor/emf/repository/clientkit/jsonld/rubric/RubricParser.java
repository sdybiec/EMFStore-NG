package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Attribute;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Clazz;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Datatype;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.EnumType;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Feature;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.FeatureMap;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Member;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Reference;
import com.humanfactor.emf.repository.transport.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Parses a <b>Rubric</b> JSON document into a {@link Rubric}, enforcing the grammar at runtime
 * ({@code docs/design/rubric-metamodel-grammar.md}). It performs the two checks the design splits: the <b>structural</b>
 * rules the meta-schema ({@code rubric.schema.json}) validates — the {@code $grammar} const, the {@code attr}/{@code ref}/
 * {@code featureMap} discriminator, member and bounds shapes, the {@code conflict} vocabulary, identifier and typeRef
 * lexical forms — and the <b>semantic</b> rules the meta-schema cannot express: every local type reference resolves,
 * {@code superTypes}/{@code opposite}/{@code id} name real things, no inheritance cycle, and no feature-name collision
 * across a class and its supertypes. A qualified {@code alias:Type} is checked only for a declared alias — the imported
 * metamodel is resolved elsewhere.
 */
public final class RubricParser {

    private static final String GRAMMAR = "vellum/rubric/1";
    private static final Pattern IDENT = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final Pattern TYPE_REF = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*(:[A-Za-z_][A-Za-z0-9_]*)?$");
    private static final Pattern CONFLICT =
            Pattern.compile("^(ordered|unordered|keyed:[A-Za-z_][A-Za-z0-9_]*|join:[A-Za-z][A-Za-z0-9_-]*)$");
    private static final Set<String> WILDCARDS = Set.of("##any", "##other", "##local");
    // The accepted key sets, named rather than inlined at each call site, so RubricSchemaConformanceTest can
    // compare them to the meta-schema's declared properties as SETS. Enumerating both sides is the only way to
    // catch a key one definition has and the other does not: a fixture-driven correspondence can only check the
    // keys its fixtures happen to use, which is how `unique` sat in the parser and not in the schema.
    static final Set<String> TOP_KEYS = Set.of("$grammar", "id", "name", "imports", "datatypes", "enums", "classes");
    static final Set<String> DATATYPE_KEYS = Set.of("base", "pattern", "format");
    static final Set<String> CLASS_KEYS = Set.of("abstract", "superTypes", "id", "features");
    static final Set<String> ATTRIBUTE_KEYS =
            Set.of("attr", "many", "ordered", "required", "unique", "bounds", "default", "conflict",
                    "transient", "readOnly");
    static final Set<String> REFERENCE_KEYS =
            Set.of("ref", "containment", "many", "ordered", "required", "bounds", "opposite", "conflict",
                    "transient", "readOnly", "collapse");
    static final Set<String> FEATURE_MAP_KEYS = Set.of("featureMap");

    private RubricParser() {
    }

    /** Parses {@code jsonText}; throws {@link RubricException} if it is not a well-formed Rubric. */
    public static Rubric parse(String jsonText) {
        return parse(Json.parse(jsonText));
    }

    /** Parses an already-parsed JSON tree. */
    public static Rubric parse(Object parsed) {
        Map<String, Object> doc = object(parsed, "<document>");
        if (!GRAMMAR.equals(doc.get("$grammar"))) {
            throw new RubricException("$grammar must be \"" + GRAMMAR + "\", was " + doc.get("$grammar"));
        }
        String id = requireNonEmptyString(doc.get("id"), "id");
        for (String key : doc.keySet()) {
            if (!TOP_KEYS.contains(key)) {
                throw new RubricException("unknown top-level key '" + key + "'");
            }
        }
        String name = doc.get("name") == null ? null : requireNonEmptyString(doc.get("name"), "name");
        Map<String, String> imports = imports(doc.get("imports"));
        Map<String, Datatype> datatypes = datatypes(doc.get("datatypes"));
        Map<String, EnumType> enums = enums(doc.get("enums"));
        Map<String, Clazz> classes = classes(doc.get("classes"));

        Rubric rubric = new Rubric(id, name, imports, datatypes, enums, classes);
        new Semantics(rubric).check();
        return rubric;
    }

    // --- structural parsing --------------------------------------------------------------------------------------

    private static Map<String, String> imports(Object raw) {
        if (raw == null) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        object(raw, "imports").forEach((alias, mm) -> {
            identifier(alias, "imports alias");
            out.put(alias, requireNonEmptyString(mm, "imports." + alias));
        });
        return Map.copyOf(out);
    }

    private static Map<String, Datatype> datatypes(Object raw) {
        if (raw == null) {
            return Map.of();
        }
        Map<String, Datatype> out = new LinkedHashMap<>();
        object(raw, "datatypes").forEach((n, def) -> {
            identifier(n, "datatype name");
            Map<String, Object> d = object(def, "datatypes." + n);
            only(d, "datatypes." + n, DATATYPE_KEYS);
            String base = requireNonEmptyString(d.get("base"), "datatypes." + n + ".base");
            if (!Rubric.BUILT_INS.contains(base)) {
                throw new RubricException("datatypes." + n + ".base must be a built-in, was " + base);
            }
            out.put(n, new Datatype(base, (String) d.get("pattern"), (String) d.get("format")));
        });
        return Map.copyOf(out);
    }

    static final Set<String> ENUM_LITERAL_KEYS = Set.of("value", "lexical");

    /**
     * A wire spelling must not collide with another literal's name, nor with another spelling. Either would make a
     * document ambiguous: {@code EnumType.nameOf} resolves names first, so a colliding spelling would be silently
     * unreachable — the same silent-no-op defect the list-only modifiers were rejected for.
     */
    private static void rejectAmbiguousSpellings(String enumName, List<String> literals, Map<String, String> lexical) {
        Map<String, String> bySpelling = new LinkedHashMap<>();
        lexical.forEach((literal, spelling) -> {
            if (literals.contains(spelling)) {
                throw new RubricException("enums." + enumName + "." + literal + ".lexical is '" + spelling
                        + "', which is already the name of another literal in this enum — a document using it would "
                        + "resolve to that literal instead, so the spelling could never be read back");
            }
            String other = bySpelling.put(spelling, literal);
            if (other != null) {
                throw new RubricException("enums." + enumName + ": literals '" + other + "' and '" + literal
                        + "' both declare the wire spelling '" + spelling + "', so a document using it is ambiguous");
            }
        });
    }

    private static Map<String, EnumType> enums(Object raw) {
        if (raw == null) {
            return Map.of();
        }
        Map<String, EnumType> out = new LinkedHashMap<>();
        object(raw, "enums").forEach((n, def) -> {
            identifier(n, "enum name");
            if (def instanceof List<?> array) {
                if (array.isEmpty()) {
                    throw new RubricException("enums." + n + " must have at least one literal");
                }
                List<String> literals = new ArrayList<>();
                for (Object lit : array) {
                    String s = String.valueOf(lit);
                    identifier(s, "enums." + n + " literal");
                    if (literals.contains(s)) {
                        throw new RubricException("enums." + n + " has duplicate literal " + s);
                    }
                    literals.add(s);
                }
                out.put(n, new EnumType(List.copyOf(literals), Map.of(), Map.of()));
            } else {
                Map<String, Object> obj = object(def, "enums." + n);
                if (obj.isEmpty()) {
                    throw new RubricException("enums." + n + " must have at least one literal");
                }
                List<String> literals = new ArrayList<>();
                Map<String, Integer> values = new LinkedHashMap<>();
                Map<String, String> lexical = new LinkedHashMap<>();
                obj.forEach((lit, val) -> {
                    identifier(lit, "enums." + n + " literal");
                    literals.add(lit);
                    if (val instanceof Number num && num.doubleValue() == num.intValue()) {
                        values.put(lit, num.intValue());
                        return;
                    }
                    // The long form: an explicit value, a wire spelling, or both. Rejecting anything else keeps the
                    // short form's meaning unambiguous — a bare value is an integer, never a spelling.
                    if (!(val instanceof Map<?, ?>)) {
                        throw new RubricException("enums." + n + "." + lit + " must be an integer, or an object "
                                + "with 'value' and/or 'lexical'");
                    }
                    Map<String, Object> spec = object(val, "enums." + n + "." + lit);
                    only(spec, "enums." + n + "." + lit, ENUM_LITERAL_KEYS);
                    if (spec.isEmpty()) {
                        throw new RubricException("enums." + n + "." + lit
                                + " declares neither 'value' nor 'lexical', so it says nothing the short form does "
                                + "not; write the literal in the array form instead");
                    }
                    Object v = spec.get("value");
                    if (v != null) {
                        if (!(v instanceof Number num2) || num2.doubleValue() != num2.intValue()) {
                            throw new RubricException("enums." + n + "." + lit + ".value must be an integer");
                        }
                        values.put(lit, num2.intValue());
                    }
                    Object lex = spec.get("lexical");
                    if (lex != null) {
                        if (!(lex instanceof String s) || s.isEmpty()) {
                            throw new RubricException("enums." + n + "." + lit + ".lexical must be a non-empty string");
                        }
                        if (s.equals(lit)) {
                            throw new RubricException("enums." + n + "." + lit + ".lexical repeats the literal name, "
                                    + "so it declares no alternative spelling and would be silently ignored");
                        }
                        lexical.put(lit, s);
                    }
                });
                rejectAmbiguousSpellings(n, literals, lexical);
                out.put(n, new EnumType(List.copyOf(literals), Map.copyOf(values), Map.copyOf(lexical)));
            }
        });
        return Map.copyOf(out);
    }

    private static Map<String, Clazz> classes(Object raw) {
        Map<String, Object> classes = object(raw, "classes");
        Map<String, Clazz> out = new LinkedHashMap<>();
        classes.forEach((n, def) -> {
            identifier(n, "class name");
            Map<String, Object> c = object(def, "classes." + n);
            only(c, "classes." + n, CLASS_KEYS);
            boolean isAbstract = bool(c.get("abstract"), "classes." + n + ".abstract");
            List<String> superTypes = typeRefList(c.get("superTypes"), "classes." + n + ".superTypes");
            String idFeature = c.get("id") == null ? null : identifier(String.valueOf(c.get("id")), "classes." + n + ".id");
            Map<String, Feature> features = features(c.get("features"), "classes." + n + ".features");
            out.put(n, new Clazz(n, isAbstract, superTypes, idFeature, features));
        });
        return Map.copyOf(out);
    }

    private static Map<String, Feature> features(Object raw, String path) {
        if (raw == null) {
            return Map.of();
        }
        Map<String, Feature> out = new LinkedHashMap<>();
        object(raw, path).forEach((n, def) -> {
            identifier(n, path + " name");
            out.put(n, feature(n, object(def, path + "." + n), path + "." + n));
        });
        return Map.copyOf(out);
    }

    private static Feature feature(String name, Map<String, Object> f, String path) {
        boolean hasAttr = f.containsKey("attr");
        boolean hasRef = f.containsKey("ref");
        boolean hasMap = f.containsKey("featureMap");
        if ((hasAttr ? 1 : 0) + (hasRef ? 1 : 0) + (hasMap ? 1 : 0) != 1) {
            throw new RubricException(path + " must carry exactly one of attr / ref / featureMap");
        }
        if (hasAttr) {
            only(f, path, ATTRIBUTE_KEYS);
            int[] b = bounds(f, path);
            boolean many = many(f, b);
            requireManyForListModifiers(f, path, many);
            return new Attribute(name, typeRef(f.get("attr"), path + ".attr"),
                    many, ordered(f), required(f, b), b[0], b[1],
                    bool(f.get("unique"), path + ".unique"), f.get("default"), conflict(f, path),
                    bool(f.get("transient"), path + ".transient"), bool(f.get("readOnly"), path + ".readOnly"));
        }
        if (hasRef) {
            only(f, path, REFERENCE_KEYS);
            int[] b = bounds(f, path);
            boolean many = many(f, b);
            requireManyForListModifiers(f, path, many);
            String opposite = f.get("opposite") == null ? null
                    : identifier(String.valueOf(f.get("opposite")), path + ".opposite");
            return new Reference(name, typeRef(f.get("ref"), path + ".ref"), bool(f.get("containment"), path + ".containment"),
                    many, ordered(f), required(f, b), b[0], b[1], opposite, conflict(f, path),
                    bool(f.get("transient"), path + ".transient"), bool(f.get("readOnly"), path + ".readOnly"),
                    collapseAcknowledged(f, path));
        }
        only(f, path, FEATURE_MAP_KEYS);
        Map<String, Object> members = object(f.get("featureMap"), path + ".featureMap");
        if (members.isEmpty()) {
            throw new RubricException(path + ".featureMap must have at least one member");
        }
        Map<String, Member> out = new LinkedHashMap<>();
        members.forEach((mn, mdef) -> {
            identifier(mn, path + ".featureMap member");
            out.put(mn, member(object(mdef, path + ".featureMap." + mn), path + ".featureMap." + mn));
        });
        return new FeatureMap(name, Map.copyOf(out));
    }

    private static Member member(Map<String, Object> m, String path) {
        boolean a = m.containsKey("attr");
        boolean r = m.containsKey("ref");
        boolean w = m.containsKey("any");
        if ((a ? 1 : 0) + (r ? 1 : 0) + (w ? 1 : 0) != 1) {
            throw new RubricException(path + " must carry exactly one of attr / ref / any");
        }
        if (a) {
            only(m, path, Set.of("attr"));
            return new Member.Attr(typeRef(m.get("attr"), path + ".attr"));
        }
        if (r) {
            only(m, path, Set.of("ref", "containment"));
            return new Member.Ref(typeRef(m.get("ref"), path + ".ref"), bool(m.get("containment"), path + ".containment"));
        }
        only(m, path, Set.of("any"));
        String constraint = String.valueOf(m.get("any"));
        if (!WILDCARDS.contains(constraint)) {
            throw new RubricException(path + ".any must be ##local / ##other / ##any, was " + constraint);
        }
        return new Member.Wildcard(constraint);
    }

    // --- modifier helpers ----------------------------------------------------------------------------------------

    /** {@code [lower, upper]}; upper {@code -1} for {@code "*"}. Derived from an explicit {@code bounds} or from many/required. */
    private static int[] bounds(Map<String, Object> f, String path) {
        Object raw = f.get("bounds");
        if (raw != null) {
            List<?> b = list(raw, path + ".bounds");
            if (b.size() != 2) {
                throw new RubricException(path + ".bounds must be [lower, upper]");
            }
            int lower = intValue(b.get(0), path + ".bounds[0]");
            if (lower < 0) {
                throw new RubricException(path + ".bounds[0] must be >= 0");
            }
            int upper = "*".equals(b.get(1)) ? -1 : intValue(b.get(1), path + ".bounds[1]");
            if (upper != -1 && upper < 1) {
                throw new RubricException(path + ".bounds[1] must be a positive integer or \"*\"");
            }
            return new int[] {lower, upper};
        }
        boolean many = bool(f.get("many"), path + ".many");
        boolean required = bool(f.get("required"), path + ".required");
        return new int[] {required ? 1 : 0, many ? -1 : 1};
    }

    private static boolean many(Map<String, Object> f, int[] bounds) {
        return bounds[1] == -1 || bounds[1] > 1;
    }

    private static boolean required(Map<String, Object> f, int[] bounds) {
        return bounds[0] >= 1;
    }

    /** Ordered defaults to {@code true} (Vellum's ordered default; JSON arrays are ordered). */
    private static boolean ordered(Map<String, Object> f) {
        Object o = f.get("ordered");
        return o == null || bool(o, "ordered");
    }


    /**
     * The {@code "collapse"} opt-out on a reference (ADR 0018 §5-E): {@code "no"} and nothing else.
     *
     * <p>Refused rather than ignored for any other value. This declaration's only effect is to stop the library
     * reporting a real hazard, so a near miss — {@code "false"}, {@code "No"}, a boolean — must not be read as
     * an acknowledgement, and must not be read as absent either: silently ignoring a misspelling leaves the
     * owner believing they declared something. The Ecore binding takes the same exact-match line for the same
     * reason; there it has no parser to refuse in, so it simply does not match.
     */
    private static boolean collapseAcknowledged(Map<String, Object> f, String path) {
        Object value = f.get("collapse");
        if (value == null) {
            return false;
        }
        if (!"no".equals(value)) {
            throw new IllegalArgumentException(path + ".collapse must be the string \"no\" if present, not "
                    + Json.write(value) + " -- it is the ADR 0018 opt-out, and a value this one does not "
                    + "recognise would silently leave the collapse reported as dangerous");
        }
        return true;
    }

    private static String conflict(Map<String, Object> f, String path) {
        Object c = f.get("conflict");
        if (c == null) {
            return null;
        }
        String s = String.valueOf(c);
        if (!CONFLICT.matcher(s).matches()) {
            throw new RubricException(path + ".conflict is not a known policy: " + s);
        }
        return s;
    }

    // --- lexical / shape helpers ---------------------------------------------------------------------------------

    private static String typeRef(Object value, String path) {
        String s = requireNonEmptyString(value, path);
        if (!TYPE_REF.matcher(s).matches()) {
            throw new RubricException(path + " is not a valid type reference: " + s);
        }
        return s;
    }

    private static List<String> typeRefList(Object raw, String path) {
        if (raw == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object item : list(raw, path)) {
            String s = typeRef(item, path + " item");
            if (out.contains(s)) {
                throw new RubricException(path + " has duplicate " + s);
            }
            out.add(s);
        }
        return List.copyOf(out);
    }

    private static String identifier(String s, String what) {
        if (!IDENT.matcher(s).matches()) {
            throw new RubricException(what + " is not a valid identifier: " + s);
        }
        return s;
    }

    private static boolean bool(Object value, String path) {
        if (value == null) {
            return false;
        }
        if (!(value instanceof Boolean b)) {
            throw new RubricException(path + " must be a boolean");
        }
        return b;
    }

    private static int intValue(Object value, String path) {
        if (value instanceof Number n && n.doubleValue() == n.intValue()) {
            return n.intValue();
        }
        throw new RubricException(path + " must be an integer");
    }

    private static String requireNonEmptyString(Object value, String path) {
        if (!(value instanceof String s) || s.isEmpty()) {
            throw new RubricException(path + " must be a non-empty string");
        }
        return s;
    }

    /**
     * The three modifiers that describe a <b>list</b>, and are therefore meaningless on a single-valued feature.
     * The grammar's own modifier table already says so — {@code ordered} and {@code conflict} are listed as
     * applying to {@code many}, and {@code unique} is defined as "a set when true, a bag otherwise", which is a
     * statement about a collection.
     */
    private static final Set<String> LIST_ONLY_KEYS = Set.of("ordered", "unique", "conflict");

    /**
     * Rejects a list modifier on a single-valued feature, because every one of them used to be accepted and then
     * silently discarded — the worst of the three possible outcomes, since the schema author has no way to
     * discover that their intent was dropped:
     *
     * <ul>
     *   <li>{@code conflict} — {@code RubricConflictPolicy} begins {@code if (!many) return;}</li>
     *   <li>{@code unique} — {@code RubricEditor} consults {@code Attribute.unique()} only on the many-valued
     *       add path; a single-valued set never reaches it</li>
     *   <li>{@code ordered} — ordering is a property of a sequence; the policy builder returns before reading it</li>
     * </ul>
     *
     * <p>Rejecting is the fix rather than honouring any of them. "Raise a conflict when two writers set this
     * scalar differently" is already the default, and a last-writer-wins register belongs to the
     * {@code JoinMergePolicy} seam, not to a per-feature keyword the policy builder ignores.
     *
     * <p>These are loader checks, not schema ones. Expressing "only when many" in JSON Schema needs conditional
     * keywords the meta-schema deliberately stays clear of, so they join the semantic rules the schema disclaims —
     * and are pinned as such in {@code RubricSchemaConformanceTest}.
     */
    private static void requireManyForListModifiers(Map<String, Object> f, String path, boolean many) {
        if (many) {
            return;
        }
        for (String key : LIST_ONLY_KEYS) {
            if (f.get(key) != null) {
                throw new RubricException(path + "." + key + " describes a list, so it applies only to a "
                        + "many-valued feature; on a single-valued one it would be silently ignored");
            }
        }
    }

    private static void only(Map<String, Object> obj, String path, Set<String> allowed) {
        for (String key : obj.keySet()) {
            if (!allowed.contains(key)) {
                throw new RubricException(path + " has unexpected key '" + key + "'");
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value, String path) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new RubricException(path + " must be an object");
        }
        return (Map<String, Object>) map;
    }

    private static List<?> list(Object value, String path) {
        if (!(value instanceof List<?> list)) {
            throw new RubricException(path + " must be an array");
        }
        return list;
    }

    // --- semantic checks (what the meta-schema cannot express) ---------------------------------------------------

    private static final class Semantics {
        private final Rubric r;

        Semantics(Rubric r) {
            this.r = r;
        }

        void check() {
            for (Clazz c : r.classes().values()) {
                for (String sup : c.superTypes()) {
                    requireClass(sup, "classes." + c.name() + ".superTypes");
                }
                noCycle(c.name(), new ArrayList<>());
                noRedeclaredInheritedFeature(c);
                for (Feature f : c.features().values()) {
                    checkFeatureTypes(c, f);
                }
                if (c.idFeature() != null) {
                    Feature id = r.feature(c.name(), c.idFeature()).orElseThrow(() -> new RubricException(
                            "classes." + c.name() + ".id names an unknown feature '" + c.idFeature() + "'"));
                    if (!(id instanceof Attribute)) {
                        throw new RubricException("classes." + c.name() + ".id must name an attribute, '" + c.idFeature() + "' is not");
                    }
                }
            }
        }

        private void checkFeatureTypes(Clazz owner, Feature f) {
            String at = "classes." + owner.name() + ".features." + f.name();
            if (f instanceof Attribute a) {
                requireDatatypeOrEnum(a.type(), at + ".attr");
            } else if (f instanceof Reference ref) {
                requireClass(ref.type(), at + ".ref");
                if (ref.opposite() != null && isLocal(ref.type())) {
                    r.feature(ref.type(), ref.opposite()).filter(o -> o instanceof Reference).orElseThrow(
                            () -> new RubricException(at + ".opposite names no reference '" + ref.opposite()
                                    + "' on " + ref.type()));
                }
            } else if (f instanceof FeatureMap map) {
                map.members().forEach((mn, m) -> {
                    if (m instanceof Member.Attr ma) {
                        requireDatatypeOrEnum(ma.type(), at + ".featureMap." + mn + ".attr");
                    } else if (m instanceof Member.Ref mr) {
                        requireClass(mr.type(), at + ".featureMap." + mn + ".ref");
                    }
                });
            }
        }

        /** A local type name is a class in this Rubric; a qualified {@code alias:Type} is not. */
        private boolean isLocal(String typeRef) {
            return !typeRef.contains(":") && r.classes().containsKey(typeRef);
        }

        private void requireClass(String typeRef, String at) {
            if (qualified(typeRef, at)) {
                return; // imported: resolved by the loader, not here
            }
            if (!r.classes().containsKey(typeRef)) {
                throw new RubricException(at + " references unknown class '" + typeRef + "'");
            }
        }

        private void requireDatatypeOrEnum(String typeRef, String at) {
            if (qualified(typeRef, at)) {
                return;
            }
            if (!Rubric.BUILT_INS.contains(typeRef) && !r.datatypes().containsKey(typeRef)
                    && !r.enums().containsKey(typeRef)) {
                throw new RubricException(at + " references unknown datatype/enum '" + typeRef + "'");
            }
        }

        /** True when {@code typeRef} is a qualified {@code alias:Type} whose alias is declared; throws if the alias is unknown. */
        private boolean qualified(String typeRef, String at) {
            int colon = typeRef.indexOf(':');
            if (colon < 0) {
                return false;
            }
            String alias = typeRef.substring(0, colon);
            if (!r.imports().containsKey(alias)) {
                throw new RubricException(at + " uses undeclared import alias '" + alias + "'");
            }
            return true;
        }

        private void noCycle(String className, List<String> stack) {
            if (stack.contains(className)) {
                throw new RubricException("inheritance cycle through " + className);
            }
            Clazz c = r.classes().get(className);
            if (c == null) {
                return;
            }
            stack.add(className);
            for (String sup : c.superTypes()) {
                if (!sup.contains(":")) {
                    noCycle(sup, stack);
                }
            }
            stack.remove(className);
        }

        private void noRedeclaredInheritedFeature(Clazz c) {
            for (String sup : c.superTypes()) {
                if (sup.contains(":")) {
                    continue;
                }
                for (Feature inherited : r.effectiveFeatures(sup)) {
                    if (c.features().containsKey(inherited.name())) {
                        throw new RubricException("classes." + c.name() + " redeclares inherited feature '"
                                + inherited.name() + "' (from " + sup + ")");
                    }
                }
            }
        }
    }
}
