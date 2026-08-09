package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme;
import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme.HybridKeyPair;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.signing.CommitSigner;
import com.humanfactor.emf.repository.signing.CommitVerifier;
import com.humanfactor.emf.repository.signing.CommitVerifier.CommitTrust;
import com.humanfactor.emf.repository.signing.SignedCommit;
import com.humanfactor.emf.repository.signing.SigningTrustStore;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The tutorial's signed-commit story (spec §14.5): the signature scheme wired into the commit workflow. A
 * committer signs each commit — its change package bound to the project, branch and base version — and the
 * server verifies the signature against the author's <em>registered</em> key before accepting it. So a commit
 * that lands in the Gutenberg history is attributable and untampered: altering the operations, replaying the
 * signature onto a different base, an unknown author, or an impostor signing under the wrong key are all
 * rejected, and only a verified commit is applied to the repository.
 *
 * <p>Runs in-process, applying verified commits to a {@link RepositoryService}. The signatures are the
 * post-quantum hybrid, so the signed-commit workflow is quantum-ready by construction.
 */
class SignedCommitVerificationSyncTest {

    private static final String PROJECT = "penguin-library";
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private PostQuantumSignatureScheme scheme;
    private CommitSigner signer;
    private SigningTrustStore trust;
    private CommitVerifier verifier;
    private HybridKeyPair aliceKey;
    private RepositoryService service;
    private Version base;

    @BeforeEach
    void signedCommitPipeline() {
        scheme = new PostQuantumSignatureScheme();
        signer = new CommitSigner(scheme);
        aliceKey = scheme.generateKeyPair();
        trust = new SigningTrustStore().register("alice", aliceKey.publicKey()); // alice's key is trusted
        verifier = new CommitVerifier(scheme, trust);

        service = new RepositoryService(new InMemoryPersistenceProvider());
        base = service.share(PROJECT, library(), log);
    }

    @Test
    void aCommitSignedByARegisteredAuthorVerifiesAndIsApplied() {
        ChangePackage change = retitle("Grimms' Fairy Tales (annotated)");
        SignedCommit commit = signer.sign("alice", PROJECT, Branch.DEFAULT, base.id(), change, aliceKey);

        // The server verifies before committing; only a trusted commit is applied.
        assertEquals(CommitTrust.TRUSTED, verifier.verify(commit));
        service.commit(commit.projectId(), commit.branch(), commit.base(), commit.change(), log);

        assertEquals("Grimms' Fairy Tales (annotated)",
                service.checkout(PROJECT).project().element(book).getAttribute("title"));
    }

    @Test
    void aTamperedCommitFailsVerification() {
        ChangePackage change = retitle("Grimms' Fairy Tales (annotated)");
        SignedCommit commit = signer.sign("alice", PROJECT, Branch.DEFAULT, base.id(), change, aliceKey);

        // An attacker swaps the operations after signing, keeping alice's signature — the canonical bytes no
        // longer match, so verification fails and the commit is never applied.
        SignedCommit tampered = new SignedCommit(commit.author(), commit.projectId(), commit.branch(),
                commit.base(), retitle("Grimms' Fairy Tales (vandalized)"), commit.signature());
        assertEquals(CommitTrust.BAD_SIGNATURE, verifier.verify(tampered));
    }

    @Test
    void anUnknownAuthorAndAnImpostorAreRejected() {
        ChangePackage change = retitle("Grimms' Fairy Tales (annotated)");

        // mallory is not in the trust store: her own signed commit is untrusted outright.
        HybridKeyPair malloryKey = scheme.generateKeyPair();
        SignedCommit fromMallory = signer.sign("mallory", PROJECT, Branch.DEFAULT, base.id(), change, malloryKey);
        assertEquals(CommitTrust.UNKNOWN_AUTHOR, verifier.verify(fromMallory));

        // Worse, mallory signs claiming to be alice — but the trust store holds alice's real key, under which
        // mallory's signature does not validate. She cannot impersonate a registered author.
        SignedCommit impersonating = signer.sign("alice", PROJECT, Branch.DEFAULT, base.id(), change, malloryKey);
        assertEquals(CommitTrust.BAD_SIGNATURE, verifier.verify(impersonating));
    }

    @Test
    void aSignatureCannotBeReplayedOntoADifferentContext() {
        ChangePackage change = retitle("Grimms' Fairy Tales (annotated)");
        SignedCommit trunkCommit = signer.sign("alice", PROJECT, Branch.DEFAULT, base.id(), change, aliceKey);
        assertEquals(CommitTrust.TRUSTED, verifier.verify(trunkCommit)); // valid where it was authored

        // The same change and signature, presented on a different branch — the context is part of the canonical
        // bytes, so the signature no longer verifies.
        SignedCommit replayedToBranch = new SignedCommit(trunkCommit.author(), trunkCommit.projectId(),
                "feature", trunkCommit.base(), trunkCommit.change(), trunkCommit.signature());
        assertEquals(CommitTrust.BAD_SIGNATURE, verifier.verify(replayedToBranch));

        // And onto a different project.
        SignedCommit replayedToProject = new SignedCommit(trunkCommit.author(), "harper-library",
                trunkCommit.branch(), trunkCommit.base(), trunkCommit.change(), trunkCommit.signature());
        assertEquals(CommitTrust.BAD_SIGNATURE, verifier.verify(replayedToProject));
    }

    // ---- helpers ---------------------------------------------------------------

    private InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        ModelElement b0 = ModelElement.create(book, "Book");
        b0.setAttribute("title", "Grimms' Fairy Tales");
        project.addElement(b0);
        return project;
    }

    private ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, title)), log);
    }
}
