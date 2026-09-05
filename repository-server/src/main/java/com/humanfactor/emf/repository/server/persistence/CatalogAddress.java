package com.humanfactor.emf.repository.server.persistence;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * The content address of a catalog metamodel: the lowercase hex SHA-256 of its {@code .ecore} bytes.
 *
 * <p>One definition, because it now has three callers and they must agree exactly. Both persistence providers
 * store blobs under it, and {@code SecuredRepositoryService} computes it <em>before</em> delegating a publish so
 * it can tell a republish of identical bytes from a repoint at different ones. Three private copies of a digest
 * is the shape this repository has already been bitten by three times over — a rule restated rather than shared
 * is a rule that is only as consistent as whoever restated it last.
 */
public final class CatalogAddress {

    private CatalogAddress() {
    }

    /** The lowercase hex SHA-256 of {@code bytes}. */
    public static String of(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 must be available", impossible);
        }
    }
}
