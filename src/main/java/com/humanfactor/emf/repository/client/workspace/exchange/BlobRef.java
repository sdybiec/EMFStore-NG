package com.humanfactor.emf.repository.client.workspace.exchange;

/** A content-addressed blob: its hash and its bytes, deduped by hash in the bundle (spec §9.5). */
public record BlobRef(String hash, byte[] content) {}
