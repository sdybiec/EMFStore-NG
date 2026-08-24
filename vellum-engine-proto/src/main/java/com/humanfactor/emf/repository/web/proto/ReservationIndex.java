package com.humanfactor.emf.repository.web.proto;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Flattens composites to their primitives — the real {@code conflict.ReservationIndex.flatten}, down-levelled. */
public final class ReservationIndex {

    private ReservationIndex() {
    }

    /*
     * DOWN-LEVEL — pattern matching in instanceof, inside a conditional expression (Java 16).
     * Original form, rejected with "pattern matching in instanceof is not supported in -source 8":
     *
     *     return op instanceof CompositeOperation c ? c.subOperationsStar() : List.of(op);
     *
     * Down-levelled to an explicit instanceof + cast, and List.of(op) (Java 9) to a mutable singleton list so the
     * prototype avoids Java 9 library APIs (a JRE-emulation axis, separate from the language level measured here).
     */
    public static List<Operation> flatten(Operation op) {
        if (op instanceof CompositeOperation) {
            return ((CompositeOperation) op).subOperationsStar();
        }
        return Collections.singletonList(op);
    }

    /** Convenience: flatten several operations into one primitive list (down-levelled from a stream flatMap). */
    public static List<Operation> flattenAll(List<Operation> ops) {
        List<Operation> primitives = new ArrayList<Operation>();
        for (Operation op : ops) {
            primitives.addAll(flatten(op));
        }
        return primitives;
    }
}
