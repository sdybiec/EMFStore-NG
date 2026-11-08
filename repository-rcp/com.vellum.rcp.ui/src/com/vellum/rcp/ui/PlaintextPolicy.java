package com.vellum.rcp.ui;

/**
 * What to do when a connection would send a password without TLS — the host's choice, as a value.
 *
 * <h2>Why this is an enum here and not a preference read there</h2>
 * {@link PlaintextConnectionGuard} read {@code VellumPreferences.getPlaintextPolicy()} and compared it against
 * two string constants, which is the same obstacle the change tree had in ADR 0020 tier 2: a reusable guard that
 * reads a named preference store brings that store with it. The guard now takes a policy, and the host decides
 * where the policy comes from.
 *
 * <p>Three values rather than a boolean because the middle one is the interesting one, and it behaves
 * differently in the two situations the guard distinguishes: {@link #WARN} prompts when a person is connecting
 * and proceeds silently on an unattended reconnect, since a prompt nobody is there to answer is a hang rather
 * than a safeguard.
 */
public enum PlaintextPolicy {

    /** Send the password over an unencrypted connection without comment. */
    ALLOW,

    /** Ask before sending it when somebody is there to ask; proceed unattended. */
    WARN,

    /** Never send it unencrypted, interactively or otherwise. */
    REFUSE;

    /**
     * The policy named by {@code text}, case-insensitively, defaulting to {@link #WARN} for anything unrecognised.
     *
     * <p>{@code WARN} rather than {@code ALLOW} on purpose: an unreadable or renamed setting should not silently
     * become the least safe option. It is also not {@code REFUSE}, because a host whose configuration has drifted
     * should still be able to connect after being told.
     */
    public static PlaintextPolicy from(String text) {
        if (text == null) {
            return WARN;
        }
        for (PlaintextPolicy policy : values()) {
            if (policy.name().equalsIgnoreCase(text.trim())) {
                return policy;
            }
        }
        return WARN;
    }
}
