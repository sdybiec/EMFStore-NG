package com.humanfactor.emf.repository.signing;

import java.io.Serializable;
import java.util.List;

/**
 * A sealed evidence {@link CustodyBundle} together with its ordered chain of {@link CustodyTransfer}s
 * (spec §14.5): the full, portable custody record — the evidence and every hand-off it has been through. The
 * originator (the bundle's custodian) is the first holder; each transfer moves it to the next.
 */
public record CustodyChain(CustodyBundle bundle, List<CustodyTransfer> transfers) implements Serializable {
    private static final long serialVersionUID = 1L;

    public CustodyChain {
        transfers = List.copyOf(transfers);
    }

    /** The custodian currently holding the evidence — the last transfer's recipient, or the originator. */
    public String currentHolder() {
        return transfers.isEmpty() ? bundle.custodian() : transfers.get(transfers.size() - 1).to();
    }
}
