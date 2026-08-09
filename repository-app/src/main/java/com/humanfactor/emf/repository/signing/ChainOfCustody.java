package com.humanfactor.emf.repository.signing;

import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme;
import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme.HybridKeyPair;
import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme.HybridPublicKey;
import com.humanfactor.emf.repository.signing.SignedCommitLog.Entry;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Seals, exports, imports and verifies a signed history as a chain-of-custody {@link CustodyBundle}
 * (spec §14.5). A custodian <em>seals</em> a history — the ordered signed commits plus the authors' trust
 * anchors — with its own signature; the bundle <em>exports</em> to portable bytes and <em>imports</em> back
 * unchanged; and any holder <em>verifies</em> it offline against the custodian's public key, needing nothing
 * from the live repository. The seal is computed over a deterministic canonical encoding of the bundle
 * (independent of the transport format), so tampering with any commit or any embedded key is caught.
 */
public final class ChainOfCustody {

    private final PostQuantumSignatureScheme scheme;

    public ChainOfCustody(PostQuantumSignatureScheme scheme) {
        this.scheme = scheme;
    }

    /** Seals a history: bundles the log's commits and the author trust anchors and signs the whole with the custodian's key. */
    public CustodyBundle seal(String custodian, HybridKeyPair custodianKey, VersionId root,
                              SignedCommitLog log, Map<String, HybridPublicKey> authorKeys) {
        List<Entry> entries = log.entries();
        byte[] seal = scheme.sign(custodianKey, canonical(root, entries, authorKeys));
        return new CustodyBundle(root, entries, authorKeys, custodian, seal);
    }

    /** Exports a bundle to portable bytes. */
    public byte[] export(CustodyBundle bundle) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
                out.writeObject(bundle);
            }
            return bytes.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("export custody bundle", e);
        }
    }

    /** Re-imports a bundle from bytes produced by {@link #export}. */
    public CustodyBundle importBundle(byte[] bytes) {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            return (CustodyBundle) in.readObject();
        } catch (Exception e) {
            throw new IllegalStateException("import custody bundle", e);
        }
    }

    /**
     * A SHA-256 fingerprint of the fully-sealed bundle (its canonical body plus the custodian seal) — a stable
     * identity for the evidence that a {@link CustodyTransferChain} hand-off binds to, so altering the bundle
     * after a transfer changes the fingerprint and breaks the custody chain.
     */
    public byte[] fingerprint(CustodyBundle bundle) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            digest.update(canonical(bundle.root(), bundle.entries(), bundle.authorKeys()));
            digest.update(bundle.seal());
            return digest.digest();
        } catch (Exception e) {
            throw new IllegalStateException("fingerprint custody bundle", e);
        }
    }

    /** Verifies the custodian seal and re-audits the enclosed history against the bundle's own trust anchors. */
    public CustodyVerification verify(CustodyBundle bundle, HybridPublicKey custodianPublicKey) {
        byte[] canonical = canonical(bundle.root(), bundle.entries(), bundle.authorKeys());
        boolean sealValid = scheme.verify(custodianPublicKey, canonical, bundle.seal());

        SigningTrustStore trust = new SigningTrustStore();
        bundle.authorKeys().forEach(trust::register);
        SignedCommitLog log = new SignedCommitLog();
        bundle.entries().forEach(entry -> log.record(entry.produced(), entry.commit()));
        AuditReport audit = new HistoryAuditor(new CommitVerifier(scheme, trust)).audit(bundle.root(), log);

        return new CustodyVerification(sealValid, audit);
    }

    /** A deterministic encoding of the bundle body (root + commits + anchors) that the custodian seal covers. */
    private static byte[] canonical(VersionId root, List<Entry> entries, Map<String, HybridPublicKey> authorKeys) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            DataOutputStream data = new DataOutputStream(out);
            data.writeUTF(root.value());
            data.writeInt(entries.size());
            for (Entry entry : entries) {
                SignedCommit commit = entry.commit();
                data.writeUTF(entry.produced().value());
                data.writeUTF(commit.author());
                writeBlock(data, CanonicalCommit.bytes(commit.projectId(), commit.branch(), commit.base(), commit.change()));
                writeBlock(data, commit.signature());
            }
            TreeMap<String, HybridPublicKey> sorted = new TreeMap<>(authorKeys); // deterministic order
            data.writeInt(sorted.size());
            for (Map.Entry<String, HybridPublicKey> author : sorted.entrySet()) {
                data.writeUTF(author.getKey());
                writeBlock(data, author.getValue().classical().getEncoded());
                writeBlock(data, author.getValue().pq().getEncoded());
            }
            data.flush();
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("canonicalize custody bundle", e);
        }
    }

    private static void writeBlock(DataOutputStream data, byte[] block) throws java.io.IOException {
        data.writeInt(block.length);
        data.write(block);
    }
}
