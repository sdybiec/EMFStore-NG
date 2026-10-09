package com.humanfactor.emf.repository.clientkit.mapping;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * A metamodel-neutral identity for a stored model's schema (ADR 0014) — the generalization of ADR 0008's
 * per-project metamodel nsURI. It answers "what schema does this model conform to?" in a way every metamodel family
 * can encode: EMF uses the {@code EPackage} nsURI; <b>Cambium</b> (versionable, upgradable EMF) additionally carries
 * package + version for the upgrade pipeline; an EMF-free family (JSON-LD / Rubric) uses whatever string identifies
 * its kind.
 *
 * <p><b>Server-opaque.</b> The server stores and compares this only as its {@link #format() string} and never parses
 * it — the metamodel-agnostic invariant (ADR 0004/0008). Only a client-side {@link ContentTypeHandler} (selected by
 * {@link #scheme()}) interprets the {@link #identifier()} and {@link #params()}.
 *
 * <p><b>Not an Eclipse content type.</b> This is unrelated to
 * {@code org.eclipse.core.runtime.content.IContentType}, which the RCP uses to <em>route editors</em>
 * ({@code ModelEditorSelector}). That axis is editor selection; this one is schema identity. Keep them distinct.
 *
 * <p>Wire form (canonical, produced by {@link #format()}):
 * <pre>
 *   scheme ':' identifier ( "; " key '=' value )*        (params in ascending key order)
 *
 *   emf:http://example.org/library/1.0
 *   cambium:http://example.org/library/1.0; pkg=com.acme.library; v=2.43
 *   rubric:acme/order; v=3
 * </pre>
 * A bare EMF nsURI (no scheme — e.g. {@code http://example.org/library/1.0} or {@code platform:/resource/…}) is
 * accepted by {@link #parse(String)} and carried forward as scheme {@value #SCHEME_EMF}, so ADR 0008 data keeps
 * working with no migration.
 *
 * @param scheme     the family scheme selecting a {@link ContentTypeHandler}; a token matching {@code [a-z][a-z0-9+.-]*}
 * @param identifier the family's primary id (EMF: the nsURI); non-blank, otherwise opaque here
 * @param params     family-private parameters (Cambium: {@code pkg}, {@code v}); keys match {@code [a-z][a-z0-9.-]*},
 *                   values carry no {@code ';'} or {@code '='}. Held as an immutable, key-ordered map so equality and
 *                   {@link #format()} are canonical regardless of construction order.
 */
public record ContentType(String scheme, String identifier, Map<String, String> params) {

    /** The scheme for EMF metamodels — a bare/legacy nsURI parses under this (ADR 0014 back-compat). */
    public static final String SCHEME_EMF = "emf";

    /**
     * The JSON-LD family ({@code repository-clientkit-jsonld}) — a document whose {@link #identifier()} is its
     * {@code @context} IRI, or the id of the Rubric that describes it. Both are JSON-LD graphs, which is what a
     * reader needs the scheme to know; which schema language describes them is what the identifier resolves.
     */
    public static final String SCHEME_JSONLD = "jsonld";

    /**
     * The scheme for <b>Cambium</b> metamodels — versionable, upgradable EMF. Its {@link #identifier()} is the stable
     * nsURI and its {@code v} parameter the version the model was written at, which is the pair an upgrade is planned
     * from; see {@code CambiumContentTypeHandler}. A separate scheme from {@value #SCHEME_EMF} because the version is
     * part of the identity: a reader that treated a Cambium stamp as plain EMF would silently drop it.
     */
    public static final String SCHEME_CAMBIUM = "cambium";

    private static final Pattern SCHEME = Pattern.compile("[a-z][a-z0-9+.-]*");
    private static final Pattern PARAM_KEY = Pattern.compile("[a-z][a-z0-9.-]*");

    public ContentType {
        Objects.requireNonNull(scheme, "scheme");
        Objects.requireNonNull(identifier, "identifier");
        Objects.requireNonNull(params, "params");
        scheme = scheme.strip();
        identifier = identifier.strip();
        if (!SCHEME.matcher(scheme).matches()) {
            throw new IllegalArgumentException("scheme must match " + SCHEME.pattern() + ": '" + scheme + "'");
        }
        if (identifier.isEmpty()) {
            throw new IllegalArgumentException("identifier must not be blank");
        }
        TreeMap<String, String> canonical = new TreeMap<>();
        for (Map.Entry<String, String> e : params.entrySet()) {
            String key = Objects.requireNonNull(e.getKey(), "param key").strip();
            String value = Objects.requireNonNull(e.getValue(), "param value").strip();
            if (!PARAM_KEY.matcher(key).matches()) {
                throw new IllegalArgumentException("param key must match " + PARAM_KEY.pattern() + ": '" + key + "'");
            }
            if (value.indexOf(';') >= 0 || value.indexOf('=') >= 0) {
                throw new IllegalArgumentException("param value must not contain ';' or '=': '" + value + "'");
            }
            canonical.put(key, value);
        }
        params = Collections.unmodifiableMap(canonical);
    }

    /** A content-type with no parameters. */
    public static ContentType of(String scheme, String identifier) {
        return new ContentType(scheme, identifier, Map.of());
    }

    /** A content-type with parameters. */
    public static ContentType of(String scheme, String identifier, Map<String, String> params) {
        return new ContentType(scheme, identifier, params);
    }

    /**
     * Parses the {@link #format() canonical string}, tolerantly. A string whose first {@code ':'} is immediately
     * followed by {@code '/'} (an nsURI authority, e.g. {@code http://…}, {@code platform:/…}), or one whose leading
     * token is not a valid {@link #scheme() scheme}, or one with no {@code ':'} at all, is treated as a <b>legacy bare
     * EMF nsURI</b> and returned as {@code emf:<text>} — the ADR 0008 → 0014 bridge. Every string {@link #format()}
     * produced round-trips back to an equal value.
     */
    public static ContentType parse(String text) {
        String s = Objects.requireNonNull(text, "text").strip();
        if (s.isEmpty()) {
            throw new IllegalArgumentException("empty content-type");
        }
        int colon = s.indexOf(':');
        if (colon < 0 || (colon + 1 < s.length() && s.charAt(colon + 1) == '/')) {
            return new ContentType(SCHEME_EMF, s, Map.of());               // bare/legacy EMF nsURI
        }
        String scheme = s.substring(0, colon);
        if (!SCHEME.matcher(scheme).matches()) {
            return new ContentType(SCHEME_EMF, s, Map.of());               // not a Vellum scheme token ⇒ legacy
        }
        String rest = s.substring(colon + 1);
        int semi = rest.indexOf(';');
        String identifier = (semi < 0 ? rest : rest.substring(0, semi)).strip();
        TreeMap<String, String> params = new TreeMap<>();
        if (semi >= 0) {
            for (String part : rest.substring(semi + 1).split(";")) {
                String p = part.strip();
                if (p.isEmpty()) {
                    continue;
                }
                int eq = p.indexOf('=');
                if (eq < 0) {
                    throw new IllegalArgumentException("malformed parameter (no '='): '" + p + "'");
                }
                params.put(p.substring(0, eq).strip(), p.substring(eq + 1).strip());
            }
        }
        return new ContentType(scheme, identifier, params);
    }

    /** The value of parameter {@code key}, if present. */
    public Optional<String> param(String key) {
        return Optional.ofNullable(params.get(key));
    }

    /** The canonical wire string (params in ascending key order); inverse of {@link #parse(String)}. */
    public String format() {
        StringBuilder sb = new StringBuilder(scheme).append(':').append(identifier);
        for (Map.Entry<String, String> e : params.entrySet()) {
            sb.append("; ").append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    @Override
    public String toString() {
        return format();
    }
}
