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
import com.humanfactor.emf.repository.signing.ChainOfCustody;
import com.humanfactor.emf.repository.signing.CommitSigner;
import com.humanfactor.emf.repository.signing.CustodyBundle;
import com.humanfactor.emf.repository.signing.CustodyVerification;
import com.humanfactor.emf.repository.signing.SignedCommit;
import com.humanfactor.emf.repository.signing.SignedCommitLog;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's chain-of-custody story (spec §14.5): a signed history is exported as a portable, self-contained
 * {@link CustodyBundle} that a third party — an auditor, a regulator — verifies <em>offline</em>, with nothing
 * from the live repository. The custodian who exports it seals the whole bundle (the ordered signed commits and
 * the authors' trust anchors) with its own signature, so the bundle is attributable and tamper-evident end to
 * end: alter any commit or swap any embedded key and the seal fails, and verifying with the wrong custodian key
 * fails too. The bundle round-trips through bytes, so the evidence travels intact.
 *
 * <p>Runs in-process: a Gutenberg history is committed and signed, sealed by an "evidence-locker" custodian,
 * exported to bytes, re-imported, and verified against the custodian's public key.
 */
class ChainOfCustodyExportSyncTest {

    private static final String PROJECT = "penguin-library";
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("system", Instant.ofEpochSecond(1_700), "edit");

    private PostQuantumSignatureScheme scheme;
    private CommitSigner signer;
    private ChainOfCustody custody;
    private HybridKeyPair aliceKey;
    private HybridKeyPair bobKey;
    private HybridKeyPair custodianKey;

    @BeforeEach
    void signingAndCustody() {
        scheme = new PostQuantumSignatureScheme();
        signer = new CommitSigner(scheme);
        custody = new ChainOfCustody(scheme);
        aliceKey = scheme.generateKeyPair();
        bobKey = scheme.generateKeyPair();
        custodianKey = scheme.generateKeyPair();
    }

    @Test
    void aSealedBundleExportsAndReimportsToTheSameTrustedVerdict() {
        CustodyBundle bundle = threeCommitHistory();

        // Export to portable bytes, hand them off, and re-import — the evidence survives the round trip.
        byte[] wire = custody.export(bundle);
        CustodyBundle received = custody.importBundle(wire);

        // A third party verifies offline with only the bundle and the custodian's public key.
        CustodyVerification verification = custody.verify(received, custodianKey.publicKey());
        assertTrue(verification.trusted());
        assertTrue(verification.sealValid());
        assertTrue(verification.audit().fullyTrusted());
        assertEquals(3, received.entries().size());
        assertEquals("evidence-locker", received.custodian());
    }

    @Test
    void tamperingWithAnExportedCommitBreaksTheSeal() {
        CustodyBundle received = custody.importBundle(custody.export(threeCommitHistory()));

        // Rewrite the middle commit's operations inside the exported bundle, keeping everything else.
        List<SignedCommitLog.Entry> entries = new ArrayList<>(received.entries());
        SignedCommit original = entries.get(1).commit();
        SignedCommit tampered = new SignedCommit(original.author(), original.projectId(), original.branch(),
                original.base(), retitle("evidence altered in transit"), original.signature());
        entries.set(1, new SignedCommitLog.Entry(entries.get(1).produced(), tampered));
        CustodyBundle doctored = new CustodyBundle(received.root(), entries, received.authorKeys(),
                received.custodian(), received.seal());

        CustodyVerification verification = custody.verify(doctored, custodianKey.publicKey());
        assertFalse(verification.sealValid());   // the seal covers every commit
        assertFalse(verification.trusted());
    }

    @Test
    void swappingAnEmbeddedTrustAnchorBreaksTheSeal() {
        // A minimal one-commit history sealed by the custodian.
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        SignedCommitLog ledger = new SignedCommitLog();
        Version root = service.share(PROJECT, library(), log);
        commit(service, ledger, root, "alice", aliceKey, "first edition");
        CustodyBundle bundle = custody.seal("evidence-locker", custodianKey, root.id(), ledger,
                Map.of("alice", aliceKey.publicKey()));

        // An attacker forges alice's commit with their own key AND swaps alice's embedded anchor to that key,
        // so the audit *in isolation* would accept it — but rewriting the anchor changes the sealed bundle.
        HybridKeyPair attacker = scheme.generateKeyPair();
        SignedCommit forged = signer.sign("alice", PROJECT, Branch.DEFAULT, root.id(),
                retitle("forged first edition"), attacker);
        CustodyBundle doctored = new CustodyBundle(root.id(),
                List.of(new SignedCommitLog.Entry(bundle.entries().get(0).produced(), forged)),
                Map.of("alice", attacker.publicKey()), bundle.custodian(), bundle.seal());

        CustodyVerification verification = custody.verify(doctored, custodianKey.publicKey());
        assertTrue(verification.audit().fullyTrusted());  // the forged commit verifies against the swapped anchor...
        assertFalse(verification.sealValid());            // ...but the custodian seal catches the anchor swap
        assertFalse(verification.trusted());

        // The genuine bundle, of course, verifies.
        assertTrue(custody.verify(bundle, custodianKey.publicKey()).trusted());
    }

    @Test
    void verifyingWithTheWrongCustodianKeyIsRejected() {
        CustodyBundle received = custody.importBundle(custody.export(threeCommitHistory()));

        // The custody chain is anchored on the custodian's key: a different custodian public key does not verify.
        HybridKeyPair impostorCustodian = scheme.generateKeyPair();
        CustodyVerification verification = custody.verify(received, impostorCustodian.publicKey());
        assertFalse(verification.sealValid());
        assertFalse(verification.trusted());
    }

    // ---- helpers ---------------------------------------------------------------

    private CustodyBundle threeCommitHistory() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        SignedCommitLog ledger = new SignedCommitLog();
        Version head = service.share(PROJECT, library(), log);
        var root = head.id();
        head = commit(service, ledger, head, "alice", aliceKey, "first edition");
        head = commit(service, ledger, head, "bob", bobKey, "second edition");
        commit(service, ledger, head, "alice", aliceKey, "third edition");
        return custody.seal("evidence-locker", custodianKey, root, ledger,
                Map.of("alice", aliceKey.publicKey(), "bob", bobKey.publicKey()));
    }

    /** Signs a commit, applies it to the repository, records it in the ledger, and returns the produced version. */
    private Version commit(RepositoryService service, SignedCommitLog ledger, Version base,
                           String author, HybridKeyPair key, String title) {
        ChangePackage change = retitle(title);
        SignedCommit signed = signer.sign(author, PROJECT, Branch.DEFAULT, base.id(), change, key);
        Version produced = service.commit(PROJECT, Branch.DEFAULT, base.id(), change, log);
        ledger.record(produced.id(), signed);
        return produced;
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
