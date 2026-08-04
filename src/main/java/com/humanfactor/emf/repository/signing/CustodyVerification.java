package com.humanfactor.emf.repository.signing;

/**
 * The result of verifying a {@link CustodyBundle} (spec §14.5): whether the custodian's {@code sealValid} seal
 * over the whole bundle holds, and the re-{@code audit} of the enclosed history against the bundle's own trust
 * anchors. A bundle is {@link #trusted()} only if both hold — the seal proves the bundle (commits and anchors)
 * is intact and attributable to the custodian, and the audit proves every enclosed commit is signed and
 * chained.
 */
public record CustodyVerification(boolean sealValid, AuditReport audit) {

    public boolean trusted() {
        return sealValid && audit.fullyTrusted();
    }
}
