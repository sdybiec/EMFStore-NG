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
import com.humanfactor.emf.repository.signing.AuditReport;
import com.humanfactor.emf.repository.signing.CommitSigner;
import com.humanfactor.emf.repository.signing.CommitVerifier;
import com.humanfactor.emf.repository.signing.CommitVerifier.CommitTrust;
import com.humanfactor.emf.repository.signing.HistoryAuditor;
import com.humanfactor.emf.repository.signing.SignedCommit;
import com.humanfactor.emf.repository.signing.SignedCommitLog;
import com.humanfactor.emf.repository.signing.SigningTrustStore;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's signed-history audit story (spec §14.5): auditing an <em>entire</em> commit history, not just
 * a single commit. Each commit in the Gutenberg library's history is signed and recorded in a
 * {@link SignedCommitLog}, and a {@link HistoryAuditor} attests the whole chain — verifying every signature
 * against the trust store <em>and</em> that each commit links to its predecessor. So beyond single-commit
 * tampering, it catches a commit spliced into, removed from, or reordered in the history: a valid signature in
 * the wrong place still breaks the chain. The audit reports per commit and pinpoints the first break.
 *
 * <p>Runs in-process; commits are applied to a {@link RepositoryService} and mirrored into the signed log, the
 * way a signing-enabled server would keep its audit trail.
 */
class SignedCommitHistoryAuditSyncTest {

    private static final String PROJECT = "penguin-library";
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("system", Instant.ofEpochSecond(1_700), "edit");

    private PostQuantumSignatureScheme scheme;
    private CommitSigner signer;
    private HistoryAuditor auditor;
    private HybridKeyPair aliceKey;
    private HybridKeyPair bobKey;
    private RepositoryService service;
    private SignedCommitLog ledger;
    private Version root;
    private Version head;

    @BeforeEach
    void signedHistory() {
        scheme = new PostQuantumSignatureScheme();
        signer = new CommitSigner(scheme);
        aliceKey = scheme.generateKeyPair();
        bobKey = scheme.generateKeyPair();
        SigningTrustStore trust = new SigningTrustStore()
                .register("alice", aliceKey.publicKey())
                .register("bob", bobKey.publicKey());
        auditor = new HistoryAuditor(new CommitVerifier(scheme, trust));

        service = new RepositoryService(new InMemoryPersistenceProvider());
        ledger = new SignedCommitLog();
        root = service.share(PROJECT, library(), log);
        head = root;
    }

    @Test
    void aFullySignedHistoryAuditsAsTrusted() {
        commit("alice", aliceKey, "first edition");
        commit("bob", bobKey, "second edition");
        commit("alice", aliceKey, "third edition");

        AuditReport report = auditor.audit(root.id(), ledger);
        assertTrue(report.fullyTrusted());
        assertEquals(-1, report.firstProblemIndex());
        assertEquals(3, report.commits().size());
        assertEquals(List.of("alice", "bob", "alice"), report.commits().stream().map(c -> c.author()).toList());
    }

    @Test
    void aTamperedCommitInTheMiddleIsPinpointed() {
        SignedCommit c1 = commit("alice", aliceKey, "first edition");
        SignedCommit c2 = commit("bob", bobKey, "second edition");
        SignedCommit c3 = commit("alice", aliceKey, "third edition");

        // An attacker rewrites the second commit's operations but keeps bob's signature; the audit rebuilds a
        // ledger with the tampered entry in place.
        SignedCommit tamperedC2 = new SignedCommit(c2.author(), c2.projectId(), c2.branch(), c2.base(),
                retitle("second edition (forged)"), c2.signature());
        SignedCommitLog tampered = new SignedCommitLog()
                .record(ledgerAt(0).produced(), c1)
                .record(ledgerAt(1).produced(), tamperedC2)
                .record(ledgerAt(2).produced(), c3);

        AuditReport report = auditor.audit(root.id(), tampered);
        assertFalse(report.fullyTrusted());
        assertEquals(1, report.firstProblemIndex()); // the middle commit
        assertEquals(CommitTrust.BAD_SIGNATURE, report.commits().get(1).trust());
        assertTrue(report.commits().get(0).ok()); // the commits around it are still fine
        assertTrue(report.commits().get(2).ok());
    }

    @Test
    void aRemovedCommitBreaksTheChain() {
        SignedCommit c1 = commit("alice", aliceKey, "first edition");
        commit("bob", bobKey, "second edition"); // v2 — will be excised from the audited ledger
        SignedCommit c3 = commit("alice", aliceKey, "third edition");

        // Someone drops the middle commit from the ledger. Every remaining signature is still valid, but c3's
        // base points at v2, which no longer precedes it — the chain check catches the excision.
        SignedCommitLog withGap = new SignedCommitLog()
                .record(ledgerAt(0).produced(), c1)
                .record(ledgerAt(2).produced(), c3);

        AuditReport report = auditor.audit(root.id(), withGap);
        assertFalse(report.fullyTrusted());
        assertEquals(1, report.firstProblemIndex());
        assertEquals(CommitTrust.TRUSTED, report.commits().get(1).trust()); // signature valid...
        assertFalse(report.commits().get(1).chained());                     // ...but the chain is broken
    }

    @Test
    void aCommitByAnUnknownAuthorInHistoryIsFlagged() {
        commit("alice", aliceKey, "first edition");

        // A rogue committer whose key was never registered slips a signed commit into the history.
        HybridKeyPair malloryKey = scheme.generateKeyPair();
        commit("mallory", malloryKey, "unauthorized edition");

        AuditReport report = auditor.audit(root.id(), ledger);
        assertFalse(report.fullyTrusted());
        assertEquals(1, report.firstProblemIndex());
        assertEquals(CommitTrust.UNKNOWN_AUTHOR, report.commits().get(1).trust());
    }

    // ---- helpers ---------------------------------------------------------------

    /** Signs a commit, applies it to the repository, and records it in the signed ledger. */
    private SignedCommit commit(String author, HybridKeyPair key, String title) {
        ChangePackage change = retitle(title);
        SignedCommit signed = signer.sign(author, PROJECT, Branch.DEFAULT, head.id(), change, key);
        Version produced = service.commit(PROJECT, Branch.DEFAULT, head.id(), change, log);
        ledger.record(produced.id(), signed);
        head = produced;
        return signed;
    }

    private SignedCommitLog.Entry ledgerAt(int index) {
        return ledger.entries().get(index);
    }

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
