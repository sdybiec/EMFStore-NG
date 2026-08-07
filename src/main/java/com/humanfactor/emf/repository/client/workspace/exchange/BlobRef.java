package com.humanfactor.emf.repository.client.workspace.exchange;

/** A content-addressed blob reference, by hash (spec §9.5). */
public record BlobRef(String hash) {}
