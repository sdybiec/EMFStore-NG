package com.humanfactor.emf.repository.transport.hessian;

/**
 * The shared query-parameter names of the snapshot-stream wire contract — the neutral vocabulary the
 * {@code SnapshotStreamClient} and {@code SnapshotStreamServlet} both speak. It lives at the codec/shared level
 * of {@code transport.hessian} so neither the client binding nor the server binding depends on the other.
 */
public final class SnapshotStreamProtocol {

    private SnapshotStreamProtocol() {
    }

    public static final String PROJECT_PARAM = "project";
    public static final String BRANCH_PARAM = "branch";
    public static final String VERSION_PARAM = "version";
}
