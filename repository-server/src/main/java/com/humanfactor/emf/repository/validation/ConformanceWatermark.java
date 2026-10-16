package com.humanfactor.emf.repository.validation;

import com.humanfactor.emf.repository.version.VersionId;

import java.util.Objects;

/**
 * A version whose state has been <b>proven conformant</b>, together with the proof of <em>what</em> established
 * that — the marker the incremental-validation contract of ADR 0013 rests on, made durable by ADR 0019 slice 4.
 *
 * <h2>Why a version id alone is not enough</h2>
 *
 * <p>Held in a field, the claim "version X is conformant" was implicitly qualified three ways by the fact that
 * it lived in one JVM: by the <em>artifact</em> the validator was built from, by the <em>validator</em> that ran,
 * and by the process that held both. Written to the database it loses all three qualifications and gains a
 * reader — another node, or the same node after an upgrade — and the claim is no longer true in the sense it was
 * made.
 *
 * <p>Two of those three can be checked from data, so they are, by recording them here and comparing on read:
 *
 * <ul>
 *   <li><b>The metamodel id and a hash of the artifact.</b> {@code uploadMetamodel} replaces a project's
 *       {@code .ecore} <em>without changing its id</em> — a corrected schema is normally the same metamodel —
 *       so the id alone cannot see the change and the content hash is the only thing that can. A state proven
 *       against the old bytes is not proven against the new ones, and on a hash mismatch the next commit
 *       validates fully, which re-establishes the invariant rather than asserting it.</li>
 *   <li><b>The validator's {@linkplain com.humanfactor.emf.repository.validate.ModelValidator#provenance()
 *       provenance}.</b> Which validator ran matters because two can disagree: a project enforced by a
 *       {@code ConformanceRegistry} entry on one node and by a factory-built validator on another is governed
 *       by different code, and only one of them proved anything.</li>
 * </ul>
 *
 * <h2>The part that cannot be checked, stated rather than hidden</h2>
 *
 * <p>A validator whose provenance is unchanged but whose <em>behaviour</em> changed — the ordinary case of
 * upgrading Vellum in place, where a stricter check is exactly what the new release adds — produces a stored
 * watermark that claims more than the new code would. The consequence is bounded but real: on that one line of
 * history, violations the new check would have found in the base are not reported until something else forces a
 * full validation.
 *
 * <p>There is no data-driven fix for that, so there are two levers instead, and both are deliberate.
 * {@link com.humanfactor.emf.repository.validate.ModelValidator#provenance()} is the validator's own to define,
 * and an implementation that changes what it checks is expected to change what it returns — which is why the
 * default is the class name rather than something that silently stays constant. And
 * {@code RepositoryService.forgetConformanceWatermark} discards one project's proof, for an operator who has
 * upgraded and wants the next commit to re-establish it from scratch.
 *
 * @param version the version proven conformant
 * @param proof an opaque token identifying what proved it; compared for equality, never parsed
 */
public record ConformanceWatermark(VersionId version, String proof) {

    public ConformanceWatermark {
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(proof, "proof");
    }

    /** Whether this watermark proves {@code base} under {@code currentProof} — the whole read-side question. */
    public boolean proves(VersionId base, String currentProof) {
        return version.equals(base) && proof.equals(currentProof);
    }
}
