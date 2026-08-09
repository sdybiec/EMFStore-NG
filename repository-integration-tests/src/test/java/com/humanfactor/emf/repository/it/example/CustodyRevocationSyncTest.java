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
import com.humanfactor.emf.repository.signing.CustodyRevocationList;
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
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's custody-revocation story (spec §14.5): a custodian in the chain is found compromised
 * <em>after</em> having handled the evidence — its signing key leaked, or it is decertified. Revoking it is the
 * custody analog of key-compromise revocation: a {@link CustodyRevocationList} names the untrusted custodian
 * (or a specific hand-off), and verification fails closed from that custodian's hand-off on — even though the
 * signature is cryptographically intact, custody is no longer trusted past the compromised link. The result
 * still attests how far custody was provably sound ({@link TransferVerification#trustedPath()}).
 *
 * <p>Runs in-process: a sealed Gutenberg history is transferred locker → lab → court → archive, then a
 * custodian is revoked and the chain re-verified against the revocation list.
 */
class CustodyRevocationSyncTest {

    private static final String PROJECT = "penguin-library";
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("system", Instant.ofEpochSecond(1_700), "edit");

    private PostQuantumSignatureScheme scheme;
    private CommitSigner signer;
    private ChainOfCustody custody;
    private CustodyTransferChain custodyChain;
    private HybridKeyPair aliceKey;
    private HybridKeyPair lockerKey;
    private HybridKeyPair labKey;
    private HybridKeyPair courtKey;
    private SigningTrustStore custodians;
    private CustodyChain chain;

    @BeforeEach
    void transferredEvidence() {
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

        chain = custodyChain.begin(sealedEvidence());
        chain = custodyChain.transfer(chain, lockerKey, "forensics-lab");   // t0: locker → lab
        chain = custodyChain.transfer(chain, labKey, "court-registry");     // t1: lab → court
        chain = custodyChain.transfer(chain, courtKey, "national-archive"); // t2: court → archive
    }

    @Test
    void revokingACustodianBreaksTheChainAtTheirHandOff() {
        // Without revocation, the whole chain is trusted.
        assertTrue(custodyChain.verify(chain, lockerKey.publicKey(), custodians).trusted());

        // The forensics lab is later found compromised and revoked. Its outgoing hand-off (lab → court) is now
        // repudiated, so custody is trusted only up to the lab receiving the evidence — not its onward transfer.
        CustodyRevocationList revoked = new CustodyRevocationList().revoke("forensics-lab");
        TransferVerification result = custodyChain.verify(chain, lockerKey.publicKey(), custodians, revoked);

        assertFalse(result.trusted());
        assertFalse(result.chainValid());
        assertEquals(1, result.firstProblemIndex()); // the lab's hand-off
        assertEquals(List.of("evidence-locker", "forensics-lab"), result.trustedPath());
        assertTrue(result.bundle().trusted()); // the evidence itself is untouched — this is revocation, not tampering
    }

    @Test
    void revokingASingleHandOffRepudiatesJustThatTransfer() {
        // Revoke one specific hand-off by its signature (e.g. later ruled invalid), leaving the custodian's
        // other actions alone.
        byte[] labToCourt = chain.transfers().get(1).signature();
        CustodyRevocationList revoked = new CustodyRevocationList().revokeTransfer(labToCourt);

        TransferVerification result = custodyChain.verify(chain, lockerKey.publicKey(), custodians, revoked);
        assertFalse(result.trusted());
        assertEquals(1, result.firstProblemIndex());
        assertEquals(List.of("evidence-locker", "forensics-lab"), result.trustedPath());
    }

    @Test
    void revocationIsScopedAndDoesNotReachBack() {
        // Revoking a custodian who never touched this chain has no effect.
        CustodyRevocationList unrelated = new CustodyRevocationList().revoke("some-other-lab");
        assertTrue(custodyChain.verify(chain, lockerKey.publicKey(), custodians, unrelated).trusted());

        // Revoking a custodian that acts later breaks only from its hand-off — earlier custody stands. The
        // court is revoked, so custody is sound through the court receiving it, but not court → archive.
        CustodyRevocationList courtRevoked = new CustodyRevocationList().revoke("court-registry");
        TransferVerification result = custodyChain.verify(chain, lockerKey.publicKey(), custodians, courtRevoked);
        assertFalse(result.trusted());
        assertEquals(2, result.firstProblemIndex());
        assertEquals(List.of("evidence-locker", "forensics-lab", "court-registry"), result.trustedPath());
    }

    @Test
    void revocationIsEnforcedAgainstTheListSuppliedAtVerificationTime() {
        // The signatures never change; whether a revoked custodian breaks the chain is decided entirely by the
        // revocation list presented at verification time (a fresh CRL check).
        assertTrue(custodyChain.verify(chain, lockerKey.publicKey(), custodians).trusted());          // no list
        assertTrue(custodyChain.verify(chain, lockerKey.publicKey(), custodians,
                new CustodyRevocationList()).trusted());                                                // empty list
        assertFalse(custodyChain.verify(chain, lockerKey.publicKey(), custodians,
                new CustodyRevocationList().revoke("forensics-lab")).trusted());                        // lab revoked
    }

    // ---- helpers ---------------------------------------------------------------

    private CustodyBundle sealedEvidence() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        SignedCommitLog ledger = new SignedCommitLog();
        Version head = service.share(PROJECT, library(), log);
        var root = head.id();
        head = commit(service, ledger, head, "first edition");
        commit(service, ledger, head, "second edition");
        return custody.seal("evidence-locker", lockerKey, root, ledger, Map.of("alice", aliceKey.publicKey()));
    }

    private Version commit(RepositoryService service, SignedCommitLog ledger, Version base, String title) {
        ChangePackage change = retitle(title);
        SignedCommit signed = signer.sign("alice", PROJECT, Branch.DEFAULT, base.id(), change, aliceKey);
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
