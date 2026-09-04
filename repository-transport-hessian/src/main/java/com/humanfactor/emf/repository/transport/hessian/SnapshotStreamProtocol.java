package com.humanfactor.emf.repository.transport.hessian;

/**
 * The shared query-parameter names of the snapshot-stream wire contract — the neutral vocabulary the
 * {@code SnapshotStreamClient} and {@code SnapshotStreamServlet} both speak. It lives at the codec/shared level
 * of {@code transport.hessian} so neither the client binding nor the server binding depends on the other.
 *
 * <p><b>Why this file carries no falsification row</b> while every other class on the deployed checkout path
 * does. An injection here cannot fail a test: both sides read the same constant, so renaming a parameter
 * renames it on the wire for the client and the server together and the stream keeps working. That is not a
 * gap in the coverage, it is the property the file exists to have — and the reason to say so here is that an
 * absence in the manifest otherwise reads the same whether it was decided or overlooked.
 */
public final class SnapshotStreamProtocol {

    private SnapshotStreamProtocol() {
    }

    public static final String PROJECT_PARAM = "project";
    public static final String BRANCH_PARAM = "branch";
    public static final String VERSION_PARAM = "version";
}
