package com.humanfactor.emf.repository.signing;

import java.util.List;

/**
 * The result of verifying a {@link CustodyChain} (spec §14.5): the underlying evidence bundle's own
 * {@link CustodyVerification}, whether the transfer chain is intact ({@code chainValid}), the ordered
 * {@code custodyPath} (every custodian that held the evidence), and where a break was first found. The chain is
 * {@link #trusted()} only if the evidence bundle is trusted <em>and</em> every hand-off verifies — so a
 * complete, unbroken custody trail from originator to current holder.
 */
public record TransferVerification(CustodyVerification bundle, boolean chainValid,
                                   List<String> custodyPath, int firstProblemIndex) {

    public TransferVerification {
        custodyPath = List.copyOf(custodyPath);
    }

    public boolean trusted() {
        return bundle.trusted() && chainValid;
    }

    /**
     * The custody path that remains sound — the holders up to and including the last one before the first
     * break (the whole path if the chain is intact). So even a broken or revoked chain still attests how far
     * custody was provably maintained.
     */
    public List<String> trustedPath() {
        return firstProblemIndex < 0 ? custodyPath : custodyPath.subList(0, firstProblemIndex + 1);
    }
}
