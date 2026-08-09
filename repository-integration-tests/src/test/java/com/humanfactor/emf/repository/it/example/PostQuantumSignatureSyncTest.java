package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.crypto.EdDsaSignatureScheme;
import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme;
import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme.HybridKeyPair;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.ObjectOutputStream;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's post-quantum signature story (spec §14.5): the third pillar after the hybrid cipher suite
 * (confidentiality) and hybrid KEM (key transport) — the <b>authenticity</b> of a commit, the layer a quantum
 * computer attacks by forging classical signatures (Shor breaks RSA/ECDSA/EdDSA). A committer signs each
 * commit's change package with a {@link PostQuantumSignatureScheme}: two independent signatures — Ed25519
 * (classical) and Ed448 (standing in for a lattice ML-DSA) — that verify only <em>together</em>, so a forger
 * must break both schemes. Signed commits become attributable and tamper-evident, and stay unforgeable even
 * if one scheme is later broken.
 *
 * <p>Signs the canonical bytes of a real {@link ChangePackage} — a Gutenberg book retitle — the same artifact
 * a signed-commit feature would cover.
 */
class PostQuantumSignatureSyncTest {

    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private PostQuantumSignatureScheme scheme;

    @BeforeEach
    void hybridSignature() {
        scheme = new PostQuantumSignatureScheme();
    }

    @Test
    void aSignedCommitVerifiesAndTamperingIsCaught() {
        HybridKeyPair committer = scheme.generateKeyPair();
        byte[] commit = commitBytes(retitle("Grimms' Fairy Tales (annotated)"));

        byte[] signature = scheme.sign(committer, commit);
        assertTrue(scheme.verify(committer.publicKey(), commit, signature)); // authentic commit verifies

        // Altering the commit — even by one operation's value — breaks the signature.
        byte[] altered = commitBytes(retitle("Grimms' Fairy Tales (unauthorized)"));
        assertFalse(scheme.verify(committer.publicKey(), altered, signature));

        // A different signer's public key does not verify it, and a mangled signature is rejected.
        assertFalse(scheme.verify(scheme.generateKeyPair().publicKey(), commit, signature));
        byte[] mangled = signature.clone();
        mangled[mangled.length - 1] ^= 0x01;
        assertFalse(scheme.verify(committer.publicKey(), commit, mangled));
    }

    @Test
    void forgingRequiresBreakingBothSchemes() {
        HybridKeyPair committer = scheme.generateKeyPair();
        HybridKeyPair attacker = scheme.generateKeyPair();
        byte[] forgedCommit = commitBytes(retitle("forged history"));

        // An attacker who has broken (only) the classical scheme can wield the committer's classical key but
        // not the PQ one — the dual signature still fails to verify, because its PQ half is signed with the
        // wrong key.
        HybridKeyPair classicalBroken = new HybridKeyPair(committer.classical(), attacker.pq());
        assertFalse(scheme.verify(committer.publicKey(), forgedCommit, scheme.sign(classicalBroken, forgedCommit)));

        // Symmetrically, breaking only the PQ scheme is not enough either.
        HybridKeyPair pqBroken = new HybridKeyPair(attacker.classical(), committer.pq());
        assertFalse(scheme.verify(committer.publicKey(), forgedCommit, scheme.sign(pqBroken, forgedCommit)));

        // Only the genuine signer, holding both keys, produces a verifiable signature.
        assertTrue(scheme.verify(committer.publicKey(), forgedCommit, scheme.sign(committer, forgedCommit)));
    }

    @Test
    void signaturesAreDeterministicAndBindTheCommit() {
        HybridKeyPair committer = scheme.generateKeyPair();
        byte[] commit = commitBytes(retitle("a page of the library"));

        // EdDSA is deterministic, so re-signing the same commit yields byte-identical signatures...
        assertArrayEquals(scheme.sign(committer, commit), scheme.sign(committer, commit));

        // ...while a different commit yields a different signature (the signature binds the message).
        byte[] otherSig = scheme.sign(committer, commitBytes(retitle("a different page")));
        assertFalse(java.util.Arrays.equals(scheme.sign(committer, commit), otherSig));
    }

    @Test
    void theSecondSchemeIsPluggableBehindTheSeam() {
        // The default hybrid names both legs; the classical leg is Ed25519, the PQ slot Ed448.
        assertTrue(scheme.id().contains("Ed25519") && scheme.id().contains("Ed448"), scheme.id());

        // The PQ leg is just a SignatureScheme — a real ML-DSA drops in here. Swapping it (shown with another
        // EdDSA scheme) still signs and verifies, proving the seam rather than the specific primitive.
        PostQuantumSignatureScheme swapped = new PostQuantumSignatureScheme(
                new EdDsaSignatureScheme("Ed25519"), new EdDsaSignatureScheme("Ed25519"));
        HybridKeyPair committer = swapped.generateKeyPair();
        byte[] commit = commitBytes(retitle("pluggable"));
        assertTrue(swapped.verify(committer.publicKey(), commit, swapped.sign(committer, commit)));
    }

    // ---- helpers ---------------------------------------------------------------

    /** The canonical bytes of a commit's change package — the artifact a signature covers. */
    private static byte[] commitBytes(ChangePackage commit) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
                out.writeObject(commit);
            }
            return bytes.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private ChangePackage retitle(String title) {
        List<AbstractOperation> ops = List.of(new AttributeOperation(book, "title", null, title));
        return new ChangePackage(ops, log);
    }
}
