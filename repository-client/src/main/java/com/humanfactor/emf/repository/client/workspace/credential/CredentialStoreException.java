package com.humanfactor.emf.repository.client.workspace.credential;

/** Unchecked failure from a {@link CredentialStore} binding (spec §13.3). */
public class CredentialStoreException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public CredentialStoreException(String message, Throwable cause) { super(message, cause); }
}
