package com.humanfactor.emf.repository.signing;

import java.io.Serializable;

/**
 * One hand-off in a chain of custody (spec §14.5): custody of an evidence bundle passing from custodian
 * {@code from} to custodian {@code to}, signed by {@code from}. It binds the evidence ({@code bundleDigest}, a
 * fingerprint of the sealed bundle) and the previous hand-off ({@code priorLink}, the prior transfer's
 * signature, or a genesis marker for the first), so the transfers form a linked, ordered chain: forging a
 * hand-off, altering the evidence, or removing/reordering a transfer all break verification.
 */
public record CustodyTransfer(String from, String to, byte[] bundleDigest, byte[] priorLink, byte[] signature)
        implements Serializable {
    private static final long serialVersionUID = 1L;
}
