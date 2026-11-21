package com.vellum.workbench.emf;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.eclipse.emf.common.util.URI;

/**
 * The {@code vellum:} URI scheme that carries a checked-out model's identity to a URI-driven EMF editor. A generated
 * EMF editor loads its model with {@code resourceSet.getResource(EditUIUtil.getURI(input), true)} — it has no notion
 * of a Vellum {@code ProjectSpace}. Opening it on a {@link URI} of this scheme lets {@link VellumLiveResourceFactory}
 * materialize the checked-out project and install the change recorder transparently, so the <em>unmodified</em>
 * generated editor edits a live, versioned model (see {@code vellum-rcp-emf-onboarding.md} §5).
 *
 * <p>The three fields — project id, model name, metamodel nsURI — are Base64URL-encoded into path segments so
 * arbitrary text (spaces, {@code /}, {@code :} in an nsURI) survives EMF URI parsing unambiguously.
 */
public final class VellumModelUri {

    public static final String SCHEME = com.humanfactor.emf.repository.clientkit.emf.VellumUris.SCHEME;

    private static final Base64.Encoder ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DEC = Base64.getUrlDecoder();

    private final String projectId;
    private final String modelName;
    private final String nsUri;

    private VellumModelUri(String projectId, String modelName, String nsUri) {
        this.projectId = projectId;
        this.modelName = modelName;
        this.nsUri = nsUri;
    }

    /** The {@code vellum:} URI identifying model {@code modelName} of the checked-out project {@code projectId}. */
    public static URI of(String projectId, String modelName, String nsUri) {
        return URI.createURI(SCHEME + ":" + encode(projectId) + "/" + encode(modelName) + "/" + encode(nsUri));
    }

    /** Parse a {@code vellum:} URI produced by {@link #of}; throws {@link IllegalArgumentException} otherwise. */
    public static VellumModelUri parse(URI uri) {
        if (uri == null || !SCHEME.equals(uri.scheme())) {
            throw new IllegalArgumentException("not a vellum: URI: " + uri);
        }
        String[] parts = uri.opaquePart().split("/", -1);
        if (parts.length != 3) {
            throw new IllegalArgumentException("malformed vellum: URI: " + uri);
        }
        return new VellumModelUri(decode(parts[0]), decode(parts[1]), decode(parts[2]));
    }

    public static boolean isVellumUri(URI uri) {
        return com.humanfactor.emf.repository.clientkit.emf.VellumUris.isVellum(uri);
    }

    public String projectId() {
        return projectId;
    }

    public String modelName() {
        return modelName;
    }

    public String nsUri() {
        return nsUri;
    }

    private static String encode(String value) {
        return ENC.encodeToString((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String value) {
        return new String(DEC.decode(value), StandardCharsets.UTF_8);
    }
}
