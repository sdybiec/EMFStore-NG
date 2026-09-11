package com.humanfactor.emf.repository.drift;

/**
 * What a {@link DriftPolicy} wants done about a mismatch — the seam EMFStore exposes as
 * {@code ESChecksumErrorHandler} (ignore / log / cancel / autocorrect), in the vocabulary Vellum can actually act
 * on.
 *
 * <p>There is no {@code IGNORE}. Ignoring drift is <b>not installing a policy</b>, which is the default and is a
 * different thing from installing one that does nothing: the first says nobody is looking, the second says
 * somebody looked and threw the answer away. Keeping them distinct is the difference between a deployment that
 * knows it is unverified and one that believes it is verified.
 */
public enum DriftAction {

    /**
     * Report it and carry on — the production default while confidence is being established.
     *
     * <p>The right first posture for a detector whose false-positive rate is not yet known in a given deployment:
     * a checksum that halts work on its first disagreement will be switched off within the day, and then nothing
     * is looking at all.
     */
    LOG,

    /**
     * Refuse to proceed, raising {@link DriftDetectedException} — for a deployment that would rather stop than
     * propagate.
     *
     * <p>The failure is silent and compounding: a divergence that commits becomes everyone's divergence. This is
     * the posture for a deployment that has decided an unavailable client is cheaper than a corrupted history.
     */
    REFUSE,

    /**
     * Discard the corrupt base and rebuild it, keeping uncommitted work — <b>re-checkout the base and replay the
     * pending log</b>.
     *
     * <p>This is the one Vellum can offer and EMFStore cannot do as cleanly, and the reason is structural: base
     * state and pending edits are separate here, so the repair throws away exactly the corruption and loses no
     * uncommitted work. EMFStore's autocorrect-by-re-checkout is lossier because it has less separation to work
     * with.
     *
     * <p>It requires an endpoint that can check a version out. One that cannot will say so rather than quietly
     * downgrading to {@link #LOG} — a repair that did not happen must not look like one that did.
     */
    REPAIR
}
