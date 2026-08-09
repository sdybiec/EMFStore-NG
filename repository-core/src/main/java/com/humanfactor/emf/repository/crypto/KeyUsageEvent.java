package com.humanfactor.emf.repository.crypto;

/**
 * One append-only record of a cryptographic key use (spec §14.5, §13.5): which tenant's key, which
 * operation ({@code "seal"} or {@code "open"}), the outcome ({@code "ok"} or {@code "denied"}), when, and
 * a short detail (byte count on success, the failure reason on denial). A denied {@code open} — a wrong
 * key or a tampered blob — is the security-relevant signal a SIEM watches for.
 */
public record KeyUsageEvent(String tenant, String operation, String outcome, long timestamp, String detail) {

    /** Whether this event is a refused key use (a failed seal/open). */
    public boolean denied() {
        return "denied".equals(outcome);
    }
}
