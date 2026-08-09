package com.humanfactor.emf.repository.blob;

/** Content-addressed reference to a stored blob — its hash (spec §14.6). */
public record BlobRef(String hash) {
}
