package com.humanfactor.emf.repository.transport.hessian;

/**
 * The routes a Hessian deployment mounts — the shared half of the wire contract, held here (beside
 * {@link SnapshotStreamProtocol}) at the codec level of {@code transport.hessian} so the client binding and the
 * server binding can agree on a path without either depending on the other.
 *
 * <p>These are not decoration. The RPC servlet is mounted at {@link #RPC_PATH}, not at the context root, so a
 * client pointed at the bare base URI reaches the container's 404 handler and fails while decoding the error
 * page — the failure names a codec problem rather than a routing one, which is a slow thing to read backwards.
 * Both sides deriving the path from one constant is what keeps that from happening again.
 *
 * <p><b>Why this file carries no falsification row.</b> That same property is what makes one impossible: change
 * a constant here and the mount and the client move together, so the port keeps working and no test can go red.
 * What is worth falsifying is not the constant's value but whether both sides still <em>use</em> it, and that is
 * already covered from the other end — {@code hessian-route-mounted} injects a route the server does not mount,
 * and {@code hessian-route-facade} injects a mount the client names no path for.
 *
 * <p>Stated rather than left blank for the reason {@link SnapshotStreamProtocol} states it: an absence in the
 * manifest reads the same whether it was decided or overlooked, and the sweep that finds untested code is
 * exactly "which files has the manifest never touched". A reason here is what keeps that sweep from stopping on
 * this file every time.
 */
public final class HessianPaths {

    private HessianPaths() {
    }

    /** Where the Hessian RPC endpoint is mounted. */
    public static final String RPC_PATH = "/rpc";

    /** Where the streaming-checkout endpoint is mounted, beside the RPC one. */
    public static final String CHECKOUT_PATH = "/checkout";

    /**
     * Where the project-management RPC endpoint is mounted (share, branches, tags, history, grants).
     *
     * <p>A second path rather than more methods on the first: an RPC skeleton dispatches exactly one interface,
     * so a surface is a route. That is a constraint of the binding, not a taxonomy anyone chose, and it is why
     * the client hands out one proxy per path instead of one object with everything on it.
     */
    public static final String RPC_PROJECTS_PATH = "/rpc/projects";

    /** Where the metamodel + catalog RPC endpoint is mounted. */
    public static final String RPC_METAMODELS_PATH = "/rpc/metamodels";

    /**
     * Where a streamed commit is posted — one header frame, then one operation frame at a time.
     *
     * <p>Deliberately the same spelling as the JSON port's {@code /commit-stream}. The two speak different
     * codecs, but they are the same route in the sense a reader cares about, and the JSON name was already in
     * {@code docs/deployment.md} being described as the thing this port lacked.
     */
    public static final String COMMIT_STREAM_PATH = "/commit-stream";

    /** Where a change set is streamed back — one status frame, then one operation frame at a time. */
    public static final String CHANGES_STREAM_PATH = "/changes-stream";
}
