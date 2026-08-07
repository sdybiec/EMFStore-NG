package com.humanfactor.emf.repository.client.workspace.exchange;

/** Deterministic encode/decode of a {@link WorkspaceExport} over WireCodec + digest seal (spec §9.3). */
public final class BundleCodec {

    public byte[] encode(WorkspaceExport export) {
        throw new UnsupportedOperationException("stub: BundleCodec.encode — spec §9.3");
    }

    public WorkspaceExport decode(byte[] bundle) {
        throw new UnsupportedOperationException("stub: BundleCodec.decode — spec §9.6");
    }
}
