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
 */
public final class HessianPaths {

    private HessianPaths() {
    }

    /** Where the Hessian RPC endpoint is mounted. */
    public static final String RPC_PATH = "/rpc";

    /** Where the streaming-checkout endpoint is mounted, beside the RPC one. */
    public static final String CHECKOUT_PATH = "/checkout";
}
