package com.humanfactor.emf.repository.client.workspace.exchange;

/** Raised when a bundle fails its seal, is malformed, or is structurally invalid (offline-client spec §9.6). */
public class BundleIntegrityException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public BundleIntegrityException(String message) { super(message); }
    public BundleIntegrityException(String message, Throwable cause) { super(message, cause); }
}
