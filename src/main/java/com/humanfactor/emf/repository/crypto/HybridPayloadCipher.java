package com.humanfactor.emf.repository.crypto;

/**
 * A hybrid {@link PayloadCipher} that cascades two independent AEADs (spec §14.5): it seals a payload with
 * an <em>inner</em> cipher and then re-seals that result with an <em>outer</em> cipher, under two
 * independently-derived keys. An adversary must break <em>both</em> primitives to recover the plaintext, so
 * a future weakness in either one — including a quantum attack that erodes one family — is not on its own
 * catastrophic. This is the "cryptographic combiner" pattern a post-quantum migration uses: run a
 * conservative, well-trusted cipher alongside a second one during the transition.
 *
 * <p>Both layers are authenticated, so tampering is caught at whichever layer verifies first.
 */
public final class HybridPayloadCipher implements PayloadCipher {

    private final PayloadCipher inner;
    private final PayloadCipher outer;

    public HybridPayloadCipher(PayloadCipher inner, PayloadCipher outer) {
        this.inner = inner;
        this.outer = outer;
    }

    @Override
    public byte[] seal(byte[] plaintext) {
        return outer.seal(inner.seal(plaintext));
    }

    @Override
    public byte[] open(byte[] sealed) {
        return inner.open(outer.open(sealed));
    }
}
