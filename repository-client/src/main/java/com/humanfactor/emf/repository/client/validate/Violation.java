package com.humanfactor.emf.repository.client.validate;

/**
 * One instance-conformance violation found by a {@link ModelValidator} — a model failing a constraint its metamodel
 * declares (ADR 0013). A {@code Violation} is a plain diagnostic: it says <em>what</em> is wrong and <em>where</em>,
 * but says nothing about what to <em>do</em> about it. The enforcement posture — repair, reject, or merely warn — is
 * the caller's decision at whichever seam ran the validator (ADR 0013 makes that posture per-seam: repair where the
 * merge can see it, reject only before a change is shared, e.g. the {@code SynchronizationController}'s pre-commit
 * gate).
 *
 * @param code      a stable kebab-case slug for the violated constraint (e.g. {@code "unknown-type"},
 *                  {@code "multiplicity"}, {@code "dangling-reference"}, {@code "type-mismatch"},
 *                  {@code "enum-membership"}, {@code "pattern"}, {@code "duplicate-reference"}) — machine-groupable
 * @param elementId the offending element's id (its {@code ModelElementId} value)
 * @param feature   the feature the violation is about, or {@code null} for an element-level violation (e.g. an unknown
 *                  or abstract type)
 * @param message   a human-readable description
 */
public record Violation(String code, String elementId, String feature, String message) {

    /** An element-level violation (no specific feature). */
    public static Violation element(String code, String elementId, String message) {
        return new Violation(code, elementId, null, message);
    }

    /** A feature-level violation. */
    public static Violation feature(String code, String elementId, String feature, String message) {
        return new Violation(code, elementId, feature, message);
    }

    @Override
    public String toString() {
        String at = feature == null ? elementId : elementId + "." + feature;
        return "[" + code + "] " + at + ": " + message;
    }
}
