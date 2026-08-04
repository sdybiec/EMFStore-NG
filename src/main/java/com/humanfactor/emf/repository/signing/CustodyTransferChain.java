package com.humanfactor.emf.repository.signing;

import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme;
import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme.HybridKeyPair;
import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme.HybridPublicKey;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Records and verifies custody hand-offs of a sealed evidence bundle (spec §14.5): the transfer chain on top of
 * a {@link ChainOfCustody} export. The current holder signs each {@link CustodyTransfer} — binding the evidence
 * fingerprint and the previous hand-off — so the evidence travels through a linked, attributable chain of
 * custodians. {@link #verify} walks the chain against a directory of custodian keys, confirming each hand-off's
 * signature, that each {@code from} is the running holder, that the evidence is unchanged throughout, and that
 * the links are contiguous — while also re-verifying the underlying bundle. The result names the full custody
 * path or pinpoints the break.
 */
public final class CustodyTransferChain {

    private static final byte[] GENESIS = "vellum/custody/genesis".getBytes(StandardCharsets.UTF_8);

    private final PostQuantumSignatureScheme scheme;
    private final ChainOfCustody custody;

    public CustodyTransferChain(PostQuantumSignatureScheme scheme) {
        this.scheme = scheme;
        this.custody = new ChainOfCustody(scheme);
    }

    /** Starts a custody chain for {@code bundle}, held by its originator (no hand-offs yet). */
    public CustodyChain begin(CustodyBundle bundle) {
        return new CustodyChain(bundle, List.of());
    }

    /** The current holder hands custody to {@code to}, signing the transfer with {@code fromKey}. */
    public CustodyChain transfer(CustodyChain chain, HybridKeyPair fromKey, String to) {
        String from = chain.currentHolder();
        byte[] digest = custody.fingerprint(chain.bundle());
        byte[] priorLink = chain.transfers().isEmpty()
                ? GENESIS
                : chain.transfers().get(chain.transfers().size() - 1).signature();
        byte[] signature = scheme.sign(fromKey, canonical(from, to, digest, priorLink));

        List<CustodyTransfer> transfers = new ArrayList<>(chain.transfers());
        transfers.add(new CustodyTransfer(from, to, digest, priorLink, signature));
        return new CustodyChain(chain.bundle(), transfers);
    }

    /**
     * Verifies the whole custody chain: the evidence bundle (seal + audit) against {@code originatorKey}, then
     * every hand-off against {@code custodianKeys}.
     */
    public TransferVerification verify(CustodyChain chain, HybridPublicKey originatorKey,
                                       SigningTrustStore custodianKeys) {
        return verify(chain, originatorKey, custodianKeys, new CustodyRevocationList());
    }

    /**
     * Verifies the chain and additionally rejects any hand-off made by a revoked custodian, or a revoked
     * hand-off itself (spec §14.5): revocation is fail-closed, so a custodian later found compromised breaks the
     * chain from its hand-off on, even though the signature is intact.
     */
    public TransferVerification verify(CustodyChain chain, HybridPublicKey originatorKey,
                                       SigningTrustStore custodianKeys, CustodyRevocationList revocations) {
        CustodyVerification bundle = custody.verify(chain.bundle(), originatorKey);
        byte[] digest = custody.fingerprint(chain.bundle());

        List<String> path = new ArrayList<>();
        path.add(chain.bundle().custodian());
        String expectedFrom = chain.bundle().custodian();
        byte[] priorLink = GENESIS;
        boolean chainValid = true;
        int firstProblem = -1;

        List<CustodyTransfer> transfers = chain.transfers();
        for (int i = 0; i < transfers.size(); i++) {
            CustodyTransfer t = transfers.get(i);
            HybridPublicKey fromKey = custodianKeys.keyFor(t.from());
            boolean ok = t.from().equals(expectedFrom)                 // the hand-off starts from the holder
                    && Arrays.equals(t.bundleDigest(), digest)         // over the unchanged evidence
                    && Arrays.equals(t.priorLink(), priorLink)         // linked to the previous hand-off
                    && fromKey != null                                 // by a known custodian
                    && !revocations.isRevoked(t.from())                // whose authority is not revoked
                    && !revocations.isTransferRevoked(t.signature())   // and the hand-off itself not revoked
                    && scheme.verify(fromKey, canonical(t.from(), t.to(), t.bundleDigest(), t.priorLink()),
                            t.signature());                            // with a valid signature
            if (!ok && firstProblem < 0) {
                firstProblem = i;
            }
            chainValid = chainValid && ok;
            path.add(t.to());
            expectedFrom = t.to();
            priorLink = t.signature();
        }

        return new TransferVerification(bundle, chainValid, path, firstProblem);
    }

    private static byte[] canonical(String from, String to, byte[] digest, byte[] priorLink) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            DataOutputStream data = new DataOutputStream(out);
            data.writeUTF(from);
            data.writeUTF(to);
            data.writeInt(digest.length);
            data.write(digest);
            data.writeInt(priorLink.length);
            data.write(priorLink);
            data.flush();
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("canonicalize custody transfer", e);
        }
    }
}
