package com.humanfactor.emf.repository.client.workspace.exchange;

/**
 * A blob carried inside an export bundle: its hash and its bytes, deduped by hash in the bundle (offline-client spec §9.5).
 * Distinct from the transport {@link com.humanfactor.emf.repository.api.BlobRef}, which is the bare content-addressed
 * <em>reference</em> (hash only) exchanged with the server — this one bundles the content for a self-contained export.
 */
public record BundledBlob(String hash, byte[] content) {}
