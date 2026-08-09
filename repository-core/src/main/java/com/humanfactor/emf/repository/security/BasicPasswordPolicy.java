package com.humanfactor.emf.repository.security;

import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The shipped {@link PasswordPolicy} (ADR&nbsp;0003 Phase&nbsp;3), per NIST&nbsp;800-63B: a <b>minimum length</b>
 * plus an optional <b>deny list</b> of unacceptable (e.g. known-breached or trivially common) passwords, matched
 * case-insensitively. No forced composition or rotation rules — those are now considered net-negative. A larger
 * offline breached-password corpus can be supplied through the same deny-list surface.
 */
public final class BasicPasswordPolicy implements PasswordPolicy {

    private final int minLength;
    private final Set<String> denied;

    public BasicPasswordPolicy(int minLength, Set<String> denied) {
        this.minLength = minLength;
        this.denied = denied.stream()
                .map(s -> s.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public void validate(char[] password) {
        if (password.length < minLength) {
            throw new WeakPasswordException("password must be at least " + minLength + " characters");
        }
        if (!denied.isEmpty() && denied.contains(new String(password).toLowerCase(Locale.ROOT))) {
            throw new WeakPasswordException("password is too common or has appeared in a breach");
        }
    }
}
