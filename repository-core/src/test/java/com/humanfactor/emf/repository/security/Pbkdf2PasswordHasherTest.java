package com.humanfactor.emf.repository.security;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The default password hasher ({@link Pbkdf2PasswordHasher}): round-trip verification, salted uniqueness,
 * constant-time rejection of wrong/foreign verifiers, rehash-on-work-factor, and the pepper property (a stolen
 * verifier is useless without the pepper). Low iteration counts keep the test fast while exercising the real KDF.
 */
class Pbkdf2PasswordHasherTest {

    private final PasswordHasher hasher = new Pbkdf2PasswordHasher(1_000, null);

    @Test
    void hashesAndVerifiesTheSamePassword() {
        String verifier = hasher.hash("correct horse".toCharArray());
        assertTrue(hasher.verify("correct horse".toCharArray(), verifier));
        assertFalse(hasher.verify("Correct Horse".toCharArray(), verifier));
    }

    @Test
    void everyHashIsSaltedSoTwoHashesOfOnePasswordDiffer() {
        assertNotEquals(hasher.hash("same".toCharArray()), hasher.hash("same".toCharArray()));
    }

    @Test
    void aForeignOrMalformedVerifierIsRejectedNotThrown() {
        assertFalse(hasher.verify("x".toCharArray(), "not-a-verifier"));
        assertFalse(hasher.verify("x".toCharArray(), "$bcrypt$..."));
        assertFalse(hasher.verify("x".toCharArray(), null));
    }

    @Test
    void needsRehashWhenTheStoredWorkFactorIsBelowTarget() {
        String weak = new Pbkdf2PasswordHasher(1_000, null).hash("pw".toCharArray());
        PasswordHasher stronger = new Pbkdf2PasswordHasher(2_000, null);
        assertTrue(stronger.needsRehash(weak));
        assertFalse(stronger.needsRehash(stronger.hash("pw".toCharArray())));
        assertTrue(stronger.needsRehash("garbage"));
    }

    @Test
    void aPepperedVerifierIsUselessWithoutThePepper() {
        byte[] pepper = "server-secret".getBytes(StandardCharsets.UTF_8);
        PasswordHasher peppered = new Pbkdf2PasswordHasher(1_000, pepper);
        PasswordHasher plain = new Pbkdf2PasswordHasher(1_000, null);

        String verifier = peppered.hash("pw".toCharArray());
        assertTrue(peppered.verify("pw".toCharArray(), verifier), "right password + right pepper verifies");
        assertFalse(plain.verify("pw".toCharArray(), verifier), "same password without the pepper does not");

        PasswordHasher wrongPepper = new Pbkdf2PasswordHasher(1_000, "other".getBytes(StandardCharsets.UTF_8));
        assertFalse(wrongPepper.verify("pw".toCharArray(), verifier), "a different pepper does not verify");
    }
}
