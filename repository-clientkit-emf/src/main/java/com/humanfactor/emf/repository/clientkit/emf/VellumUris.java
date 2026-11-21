package com.humanfactor.emf.repository.clientkit.emf;

import org.eclipse.emf.common.util.URI;

/**
 * Whether a resource URI names a Vellum model: the {@code vellum:} scheme a host opens a generated EMF editor on.
 *
 * <p><b>Why here, and this little.</b> A Vellum-aware generated editor must answer for itself that it is never dirty and
 * cannot Save As while it shows a Vellum model, because a host without the Vellum workbench will not answer for it. To
 * do that it must recognise the URI, and it can depend only on what a third-party editor can: this bundle and
 * {@code com.vellum.emf.ui}, neither of which requires the workbench. The workbench's {@code VellumModelUri}, which also
 * encodes and parses the project, model and metamodel, stays in the workbench and takes its scheme from here.
 */
public final class VellumUris {

    /** The scheme of a Vellum model's URI. */
    public static final String SCHEME = "vellum";

    private VellumUris() {
    }

    /** Whether {@code uri} names a Vellum model; {@code false} for {@code null}. */
    public static boolean isVellum(URI uri) {
        return uri != null && SCHEME.equals(uri.scheme());
    }
}
