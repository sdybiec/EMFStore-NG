package com.humanfactor.emf.repository.web.proto;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import jsinterop.annotations.JsType;

/**
 * The J2CL entrypoint — a `@JsType` so the transpile has an exported surface to compile the slice from. It drives the
 * real opposite-reservation merge logic through the down-levelled classes end to end, which is what proves the *whole
 * cluster* (not just one file) transpiles once the Java 17 idioms are removed.
 *
 * <p>Each method returns a JS-friendly primitive so a Web Worker (or a smoke test) can call it across the JsInterop
 * boundary without marshalling model types.
 */
@JsType
public final class VellumEngineProto {

    private VellumEngineProto() {
    }

    /**
     * Two ops set the same target's single-valued opposite endpoint to different owners → a HARD conflict.
     * {@code A.ref = T} implies {@code T.opp = A}; {@code B.ref = T} implies {@code T.opp = B}; A ≠ B contradicts.
     * Returns the severity label ("hard (interactive)").
     */
    public static String oppositeConflictDemo() {
        ModelElementId target = ModelElementId.of("T");
        ModelElementId a = ModelElementId.of("A");
        ModelElementId b = ModelElementId.of("B");
        Set<String> singleValuedOpposites = new HashSet<String>();
        singleValuedOpposites.add("owner");

        Operation local = new SingleReferenceOperation(a, "owner", true, target, null);   // A.ref = T
        Operation incoming = new SingleReferenceOperation(b, "owner", true, target, null); // B.ref = T

        Severity severity = OppositeReservations.conflict(local, incoming, singleValuedOpposites);
        return severity.label();
    }

    /** The same two ops, but the opposite dimension is not enabled (empty set) → inert, NONE. */
    public static boolean isInertWithoutOppositeDimension() {
        ModelElementId target = ModelElementId.of("T");
        Operation local = new SingleReferenceOperation(ModelElementId.of("A"), "owner", true, target, null);
        Operation incoming = new SingleReferenceOperation(ModelElementId.of("B"), "owner", true, target, null);
        return OppositeReservations.conflict(local, incoming, new HashSet<String>()) == Severity.NONE;
    }

    /** A composite of the two conflicting primitives, flattened then graded — exercises the flatten pattern-match. */
    public static String compositeMaxSeverity() {
        ModelElementId target = ModelElementId.of("T");
        ModelElementId owner = ModelElementId.of("O");
        List<Operation> subs = new ArrayList<Operation>();
        subs.add(new SingleReferenceOperation(ModelElementId.of("A"), "owner", true, target, null));
        subs.add(new SingleReferenceOperation(ModelElementId.of("B"), "owner", true, target, null));
        Operation composite = new CompositeOperation(owner, subs);

        List<Operation> primitives = ReservationIndex.flatten(composite);
        Set<String> opposites = new HashSet<String>();
        opposites.add("owner");
        List<OppositeReservations.Claim> claims = OppositeReservations.claims(primitives, opposites);

        // Grade the flattened claims against themselves split in two, then wrap in a ConflictResult for maxSeverity().
        List<OppositeReservations.Claim> first = claims.subList(0, 1);
        List<OppositeReservations.Claim> rest = claims.subList(1, claims.size());
        Severity severity = OppositeReservations.conflict(first, rest);

        List<Conflict> conflicts = new ArrayList<Conflict>();
        conflicts.add(new Conflict(subs.get(0), subs.get(1), severity));
        return new ConflictResult(conflicts).maxSeverity().label();
    }
}
