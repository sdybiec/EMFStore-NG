package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A deliberately small JSON Schema validator, covering <b>exactly</b> the Draft 2020-12 keywords that
 * {@code docs/design/rubric.schema.json} uses — and refusing anything it does not understand.
 *
 * <h2>Why not a real validator library</h2>
 *
 * <p>This module is dependency-light on purpose: the JSON-LD tier parses JSON with the transport's own
 * {@code Json} rather than pulling Jackson, and the rest of the repo scopes optional libraries {@code provided}.
 * A full JSON Schema implementation (plus its Jackson transitive) is a large addition for one test, so this
 * covers the closed keyword set the meta-schema actually uses instead.
 *
 * <h2>Why that is safe here, and how it is kept safe</h2>
 *
 * <p>A hand-rolled validator that silently under-checks is worse than none — it turns a green test into false
 * confidence, which is the exact failure this test exists to prevent. Two things guard against it:
 *
 * <ul>
 *   <li><b>It fails closed.</b> {@link #validate} throws on any keyword it does not implement, so a future edit
 *       to the meta-schema that reaches for {@code if}/{@code allOf}/{@code $dynamicRef} breaks this test loudly
 *       rather than being quietly ignored. An unrecognised keyword is a build failure, not a pass.</li>
 *   <li><b>Every keyword is demonstrated rejecting.</b> {@code RubricSchemaConformanceTest} carries a
 *       per-keyword fault-injection suite: for each keyword below there is a document that violates exactly that
 *       keyword and a test asserting this validator reports it. The validator's own correctness is therefore
 *       shown, not assumed.</li>
 * </ul>
 *
 * <p>Supported: {@code type}, {@code $ref} (local {@code #/$defs/*} only), {@code properties},
 * {@code additionalProperties} (schema or {@code false}), {@code required}, {@code propertyNames},
 * {@code minProperties}, {@code enum}, {@code const}, {@code pattern}, {@code minLength}, {@code items}
 * (schema or {@code false}), {@code prefixItems}, {@code minItems}, {@code maxItems}, {@code uniqueItems},
 * {@code minimum}, {@code oneOf}, and boolean schemas ({@code true}/{@code false}). Annotations
 * ({@code $schema}, {@code $id}, {@code $defs}, {@code title}, {@code description}, {@code format},
 * {@code default}) are ignored — {@code format} is an annotation in 2020-12, not an assertion.
 */
final class MiniJsonSchema {

    /** Keywords carrying no assertion; ignored rather than rejected. */
    private static final Set<String> ANNOTATIONS =
            Set.of("$schema", "$id", "$defs", "$comment", "title", "description", "format", "default", "examples");

    /** Every keyword this validator asserts on. Anything outside these two sets fails closed. */
    private static final Set<String> SUPPORTED = Set.of(
            "type", "$ref", "properties", "additionalProperties", "required", "propertyNames", "minProperties",
            "enum", "const", "pattern", "minLength", "items", "prefixItems", "minItems", "maxItems",
            "uniqueItems", "minimum", "oneOf");

    private final Map<String, Object> root;

    MiniJsonSchema(Map<String, Object> root) {
        this.root = root;
    }

    /** @return the violations found; empty means {@code instance} conforms. */
    List<String> validate(Object instance) {
        List<String> errors = new ArrayList<>();
        check(instance, root, "$", errors);
        return errors;
    }

    // ---- the walk -------------------------------------------------------------------------------------------

    private void check(Object value, Object schema, String path, List<String> errors) {
        if (schema instanceof Boolean allowed) {          // boolean schema: true accepts, false rejects
            if (!allowed) {
                errors.add(path + ": schema is false — nothing is valid here");
            }
            return;
        }
        if (!(schema instanceof Map)) {
            throw new IllegalStateException("not a schema at " + path + ": " + schema);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> s = (Map<String, Object>) schema;

        for (String keyword : s.keySet()) {               // fail closed on anything unimplemented
            if (!SUPPORTED.contains(keyword) && !ANNOTATIONS.contains(keyword)) {
                throw new IllegalStateException(
                        "MiniJsonSchema does not implement keyword '" + keyword + "' (at " + path + "). "
                        + "The meta-schema has grown past this validator — implement it and add a "
                        + "fault-injection case, or the rule would go unchecked.");
            }
        }

        if (s.get("$ref") instanceof String ref) {
            check(value, resolve(ref), path, errors);
            return;                                        // these $refs are the whole schema, never a sibling
        }
        if (s.get("type") instanceof String type && !typeMatches(value, type)) {
            errors.add(path + ": expected type " + type + " but was " + describe(value));
            return;                                        // further keywords assume the type held
        }
        if (s.containsKey("const") && !equalJson(value, s.get("const"))) {
            errors.add(path + ": expected const " + s.get("const") + " but was " + describe(value));
        }
        if (s.get("enum") instanceof List<?> allowed && allowed.stream().noneMatch(a -> equalJson(value, a))) {
            errors.add(path + ": " + describe(value) + " is not one of " + allowed);
        }
        if (s.get("oneOf") instanceof List<?> branches) {
            long matches = branches.stream().filter(b -> {
                List<String> branchErrors = new ArrayList<>();
                check(value, b, path, branchErrors);
                return branchErrors.isEmpty();
            }).count();
            if (matches != 1) {
                errors.add(path + ": matched " + matches + " oneOf branches, expected exactly 1");
            }
        }
        if (value instanceof String str) {
            checkString(str, s, path, errors);
        } else if (value instanceof Map<?, ?> obj) {
            checkObject(obj, s, path, errors);
        } else if (value instanceof List<?> arr) {
            checkArray(arr, s, path, errors);
        } else if (value instanceof Number n && s.get("minimum") instanceof Number min
                && n.doubleValue() < min.doubleValue()) {
            errors.add(path + ": " + n + " < minimum " + min);
        }
    }

    private void checkString(String str, Map<String, Object> s, String path, List<String> errors) {
        if (s.get("pattern") instanceof String regex && !Pattern.compile(regex).matcher(str).find()) {
            errors.add(path + ": \"" + str + "\" does not match " + regex);
        }
        if (s.get("minLength") instanceof Number min && str.length() < min.intValue()) {
            errors.add(path + ": \"" + str + "\" is shorter than minLength " + min);
        }
    }

    private void checkObject(Map<?, ?> obj, Map<String, Object> s, String path, List<String> errors) {
        if (s.get("required") instanceof List<?> required) {
            for (Object key : required) {
                if (!obj.containsKey(key)) {
                    errors.add(path + ": missing required property '" + key + "'");
                }
            }
        }
        if (s.get("minProperties") instanceof Number min && obj.size() < min.intValue()) {
            errors.add(path + ": has " + obj.size() + " properties, minProperties is " + min);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> properties =
                s.get("properties") instanceof Map ? (Map<String, Object>) s.get("properties") : Map.of();
        Object additional = s.get("additionalProperties");

        for (Map.Entry<?, ?> e : obj.entrySet()) {
            String key = String.valueOf(e.getKey());
            String child = path + "." + key;
            if (s.containsKey("propertyNames")) {
                List<String> nameErrors = new ArrayList<>();
                check(key, s.get("propertyNames"), child + " (name)", nameErrors);
                errors.addAll(nameErrors);
            }
            if (properties.containsKey(key)) {
                check(e.getValue(), properties.get(key), child, errors);
            } else if (Boolean.FALSE.equals(additional)) {
                errors.add(path + ": unexpected property '" + key + "'");
            } else if (additional != null) {
                check(e.getValue(), additional, child, errors);
            }
        }
    }

    private void checkArray(List<?> arr, Map<String, Object> s, String path, List<String> errors) {
        if (s.get("minItems") instanceof Number min && arr.size() < min.intValue()) {
            errors.add(path + ": has " + arr.size() + " items, minItems is " + min);
        }
        if (s.get("maxItems") instanceof Number max && arr.size() > max.intValue()) {
            errors.add(path + ": has " + arr.size() + " items, maxItems is " + max);
        }
        if (Boolean.TRUE.equals(s.get("uniqueItems"))) {
            Set<String> seen = new LinkedHashSet<>();
            for (Object item : arr) {
                if (!seen.add(String.valueOf(item))) {
                    errors.add(path + ": duplicate item " + describe(item) + " under uniqueItems");
                }
            }
        }
        List<?> prefix = s.get("prefixItems") instanceof List<?> p ? p : List.of();
        for (int i = 0; i < arr.size(); i++) {
            if (i < prefix.size()) {
                check(arr.get(i), prefix.get(i), path + "[" + i + "]", errors);
            } else if (s.containsKey("items")) {
                check(arr.get(i), s.get("items"), path + "[" + i + "]", errors);
            }
        }
    }

    // ---- helpers --------------------------------------------------------------------------------------------

    private Object resolve(String ref) {
        if (!ref.startsWith("#/$defs/")) {
            throw new IllegalStateException("MiniJsonSchema resolves only local #/$defs/* refs, not: " + ref);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> defs = (Map<String, Object>) root.get("$defs");
        Object target = defs == null ? null : defs.get(ref.substring("#/$defs/".length()));
        if (target == null) {
            throw new IllegalStateException("unresolved $ref: " + ref);
        }
        return target;
    }

    private static boolean typeMatches(Object value, String type) {
        return switch (type) {
            case "object" -> value instanceof Map;
            case "array" -> value instanceof List;
            case "string" -> value instanceof String;
            case "boolean" -> value instanceof Boolean;
            case "integer" -> value instanceof Long || (value instanceof Double d && d == Math.floor(d));
            case "number" -> value instanceof Number;
            case "null" -> value == null;
            default -> throw new IllegalStateException("unknown type keyword: " + type);
        };
    }

    /** JSON equality over the parser's value types; numbers compare by value so 1 and 1.0 agree. */
    private static boolean equalJson(Object a, Object b) {
        if (a instanceof Number x && b instanceof Number y) {
            return x.doubleValue() == y.doubleValue();
        }
        return a == null ? b == null : a.equals(b);
    }

    private static String describe(Object value) {
        if (value == null) {
            return "null";
        }
        return value instanceof String s ? "\"" + s + "\"" : value.toString();
    }
}
