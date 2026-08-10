package com.humanfactor.emf.repository.admin.retention;

/** Thrown when a commit would exceed a project quota (spec §13.2, §14.7). */
public final class QuotaExceededException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public QuotaExceededException(String message) {
        super(message);
    }
}
