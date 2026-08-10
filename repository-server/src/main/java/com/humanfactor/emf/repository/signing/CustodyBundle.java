package com.humanfactor.emf.repository.signing;

import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme.HybridPublicKey;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.Serializable;
import java.util.List;
import java.util.Map;

/**
 * A portable, self-contained chain-of-custody record of a signed history (spec §14.5): everything a third
 * party needs to verify it offline — the {@code root} version, the ordered signed commits ({@code entries}),
 * and the {@code authorKeys} trust anchors — plus a {@code custodian} identity and a {@code seal} the custodian
 * signed over the whole bundle. The seal is the chain of custody: it binds the commits <em>and</em> the
 * embedded trust anchors together, so nothing in the bundle — not a commit, not an author's key — can be
 * altered without the seal failing, and the bundle is attributable to the custodian who exported it.
 */
public record CustodyBundle(VersionId root, List<SignedCommitLog.Entry> entries,
                            Map<String, HybridPublicKey> authorKeys, String custodian, byte[] seal)
        implements Serializable {
    private static final long serialVersionUID = 1L;

    public CustodyBundle {
        entries = List.copyOf(entries);
        authorKeys = Map.copyOf(authorKeys);
    }
}
