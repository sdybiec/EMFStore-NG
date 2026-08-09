package com.humanfactor.emf.repository.security;

/**
 * A rule new local passwords must satisfy (spec §10; ADR&nbsp;0003 Phase&nbsp;3), enforced by
 * {@link com.humanfactor.emf.repository.security.server.LocalUserAdmin LocalUserAdmin} on create / reset /
 * change. Optional — {@link #NONE} accepts anything, the default until a policy is configured. The shipped
 * binding is {@link BasicPasswordPolicy} (a length floor plus an optional deny list), following NIST&nbsp;800-63B:
 * favour length and breached-password screening over forced composition and rotation.
 */
@FunctionalInterface
public interface PasswordPolicy {

    /** Accepts any password — the default when no policy is configured. */
    PasswordPolicy NONE = password -> {
    };

    /**
     * Validates {@code password}, throwing {@link WeakPasswordException} if it is unacceptable. The caller owns
     * the array and clears it afterwards.
     */
    void validate(char[] password);
}
