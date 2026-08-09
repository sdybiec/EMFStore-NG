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
import com.humanfactor.emf.repository.signing.CustodyChain;
import com.humanfactor.emf.repository.signing.CustodyTransfer;
import com.humanfactor.emf.repository.signing.CustodyTransferChain;
import com.humanfactor.emf.repository.signing.SignedCommit;
import com.humanfactor.emf.repository.signing.SignedCommitLog;
import com.humanfactor.emf.repository.signing.SigningTrustStore;
import com.humanfactor.emf.repository.signing.TransferVerification;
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
 * The tutorial's chain-of-custody transfer story (spec §14.5): a sealed evidence bundle doesn't just sit with
 * one custodian — it is <em>handed off</em> through a chain of them (an evidence locker, a forensics lab, a
 * court registry), each signing as it receives and passes the evidence on. A {@link CustodyTransferChain}
 * records every hand-off, binding the evidence fingerprint and the previous transfer, so the whole custody
 * trail is traceable and attributable: verification names every custodian that held it and catches a forged
 * hand-off, evidence altered in someone's care, or a custodian excised from the chain.
 *
 * <p>Runs in-process: a signed Gutenberg history is sealed, then transferred locker → lab → court, and the
 * full chain is verified against a directory of custodian keys.
 */
class CustodyTransferSyncTest {

    private static final String PROJECT = "penguin-library";
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("system", Instant.ofEpochSecond(1_700), "edit");

    private PostQuantumSignatureScheme scheme;
    private CommitSigner signer;
    private ChainOfCustody custody;
    private CustodyTransferChain custodyChain;
    private HybridKeyPair aliceKey;
    private HybridKeyPair lockerKey;   // originator / evidence-locker
    private HybridKeyPair labKey;      // forensics-lab
    private HybridKeyPair courtKey;    // court-registry
    private SigningTrustStore custodians;

    @BeforeEach
    void signingAndCustody() {
        scheme = new PostQuantumSignatureScheme();
        signer = new CommitSigner(scheme);
        custody = new ChainOfCustody(scheme);
        custodyChain = new CustodyTransferChain(scheme);
        aliceKey = scheme.generateKeyPair();
        lockerKey = scheme.generateKeyPair();
        labKey = scheme.generateKeyPair();
        courtKey = scheme.generateKeyPair();
        custodians = new SigningTrustStore()
                .register("evidence-locker", lockerKey.publicKey())
                .register("forensics-lab", labKey.publicKey())
                .register("court-registry", courtKey.publicKey());
    }

    @Test
    void evidencePassesThroughAChainOfCustodiansAndVerifies() {
        CustodyChain chain = custodyChain.begin(sealedEvidence());
        chain = custodyChain.transfer(chain, lockerKey, "forensics-lab"); // locker → lab
        chain = custodyChain.transfer(chain, labKey, "court-registry");   // lab → court

        TransferVerification result = custodyChain.verify(chain, lockerKey.publicKey(), custodians);
        assertTrue(result.trusted());
        assertTrue(result.chainValid());
        assertTrue(result.bundle().trusted());
        assertEquals(List.of("evidence-locker", "forensics-lab", "court-registry"), result.custodyPath());
        assertEquals("court-registry", chain.currentHolder());
    }

    @Test
    void aForgedHandOffIsDetected() {
        CustodyChain chain = custodyChain.begin(sealedEvidence());
        chain = custodyChain.transfer(chain, lockerKey, "forensics-lab");
        chain = custodyChain.transfer(chain, labKey, "court-registry");

        // An attacker rewrites the second hand-off, re-signing it with their own key while claiming to be the
        // forensics lab — but it's checked against the lab's registered key, so it fails.
        HybridKeyPair attacker = scheme.generateKeyPair();
        List<CustodyTransfer> transfers = new ArrayList<>(chain.transfers());
        CustodyTransfer real = transfers.get(1);
        CustodyChain forgedSoFar = new CustodyChain(chain.bundle(), List.of(transfers.get(0)));
        // Re-sign the same hand-off with the attacker's key via a throwaway chain, then splice it in.
        CustodyChain reSigned = custodyChain.transfer(forgedSoFar, attacker, real.to());
        transfers.set(1, reSigned.transfers().get(1));
        CustodyChain tampered = new CustodyChain(chain.bundle(), transfers);

        TransferVerification result = custodyChain.verify(tampered, lockerKey.publicKey(), custodians);
        assertFalse(result.chainValid());
        assertEquals(1, result.firstProblemIndex());
        assertFalse(result.trusted());
    }

    @Test
    void alteringTheEvidenceInSomeonesCareIsDetected() {
        CustodyBundle evidence = sealedEvidence();
        CustodyChain chain = custodyChain.begin(evidence);
        chain = custodyChain.transfer(chain, lockerKey, "forensics-lab");
        chain = custodyChain.transfer(chain, labKey, "court-registry");

        // While the lab holds it, a commit inside the bundle is rewritten. The fingerprint the hand-offs signed
        // no longer matches, so the chain — and the bundle seal — both fail.
        List<SignedCommitLog.Entry> entries = new ArrayList<>(evidence.entries());
        SignedCommit original = entries.get(0).commit();
        SignedCommit doctored = new SignedCommit(original.author(), original.projectId(), original.branch(),
                original.base(), retitle("evidence altered in the lab"), original.signature());
        entries.set(0, new SignedCommitLog.Entry(entries.get(0).produced(), doctored));
        CustodyBundle altered = new CustodyBundle(evidence.root(), entries, evidence.authorKeys(),
                evidence.custodian(), evidence.seal());
        CustodyChain withAlteredEvidence = new CustodyChain(altered, chain.transfers());

        TransferVerification result = custodyChain.verify(withAlteredEvidence, lockerKey.publicKey(), custodians);
        assertFalse(result.bundle().sealValid());  // the bundle seal catches the edit
        assertFalse(result.chainValid());          // and every hand-off's fingerprint no longer matches
        assertEquals(0, result.firstProblemIndex());
        assertFalse(result.trusted());
    }

    @Test
    void excisingACustodianBreaksTheChain() {
        CustodyChain chain = custodyChain.begin(sealedEvidence());
        chain = custodyChain.transfer(chain, lockerKey, "forensics-lab");   // t0
        chain = custodyChain.transfer(chain, labKey, "court-registry");     // t1
        chain = custodyChain.transfer(chain, courtKey, "national-archive"); // t2

        // Someone tries to hide that the forensics lab ever held the evidence by dropping the middle hand-off.
        List<CustodyTransfer> withoutLab = new ArrayList<>(chain.transfers());
        withoutLab.remove(1); // remove lab → court
        CustodyChain gapped = new CustodyChain(chain.bundle(), withoutLab);

        // The remaining court → archive hand-off no longer starts from the running holder (still the lab) and
        // its prior-link points at a transfer that is gone — the excision is caught.
        TransferVerification result = custodyChain.verify(gapped, lockerKey.publicKey(), custodians);
        assertFalse(result.chainValid());
        assertEquals(1, result.firstProblemIndex());
        assertFalse(result.trusted());
    }

    // ---- helpers ---------------------------------------------------------------

    /** A signed two-commit Gutenberg history, sealed by the evidence-locker custodian. */
    private CustodyBundle sealedEvidence() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        SignedCommitLog ledger = new SignedCommitLog();
        Version head = service.share(PROJECT, library(), log);
        var root = head.id();
        head = commit(service, ledger, head, "alice", "first edition");
        commit(service, ledger, head, "alice", "second edition");
        return custody.seal("evidence-locker", lockerKey, root, ledger, Map.of("alice", aliceKey.publicKey()));
    }

    private Version commit(RepositoryService service, SignedCommitLog ledger, Version base, String author, String title) {
        ChangePackage change = retitle(title);
        SignedCommit signed = signer.sign(author, PROJECT, Branch.DEFAULT, base.id(), change, aliceKey);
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
