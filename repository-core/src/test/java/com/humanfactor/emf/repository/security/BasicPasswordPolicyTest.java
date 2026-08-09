package com.humanfactor.emf.repository.security;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The shipped password policy ({@link BasicPasswordPolicy}, ADR&nbsp;0003 Phase&nbsp;3): a length floor plus a
 * case-insensitive deny list, and nothing more (no forced composition, per NIST&nbsp;800-63B).
 */
class BasicPasswordPolicyTest {

    @Test
    void rejectsPasswordsShorterThanTheFloor() {
        PasswordPolicy policy = new BasicPasswordPolicy(8, Set.of());
        assertThrows(WeakPasswordException.class, () -> policy.validate("short".toCharArray()));
        assertDoesNotThrow(() -> policy.validate("long-enough".toCharArray()));
    }

    @Test
    void rejectsDeniedPasswordsCaseInsensitively() {
        PasswordPolicy policy = new BasicPasswordPolicy(0, Set.of("password", "hunter2"));
        assertThrows(WeakPasswordException.class, () -> policy.validate("password".toCharArray()));
        assertThrows(WeakPasswordException.class, () -> policy.validate("PassWord".toCharArray()));
        assertThrows(WeakPasswordException.class, () -> policy.validate("HUNTER2".toCharArray()));
        assertDoesNotThrow(() -> policy.validate("s0mething-else".toCharArray()));
    }

    @Test
    void noneAcceptsAnything() {
        assertDoesNotThrow(() -> PasswordPolicy.NONE.validate("x".toCharArray()));
        assertDoesNotThrow(() -> PasswordPolicy.NONE.validate("".toCharArray()));
    }
}
