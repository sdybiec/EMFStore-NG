package com.humanfactor.emf.repository.web.proto;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The opposite-endpoint reservation of a bidirectional reference edit — a faithful Java-8 down-level of the real
 * {@code conflict.OppositeReservations}. This is the exemplar that carries the two heaviest idiom conversions:
 * the nested {@code record Claim} → a final value class, and three {@code instanceof} pattern-match sites → explicit
 * {@code instanceof} + cast. The merge logic (attach-vs-detach on the same single-valued opposite endpoint is a HARD
 * conflict) is unchanged, statement for statement.
 */
public final class OppositeReservations {

    private OppositeReservations() {
    }

    /*
     * DOWN-LEVEL — record (Java 16) → final value class.
     * Original form, rejected with "records are not supported in -source 8":
     *
     *     record Claim(ModelElementId target, String feature, ModelElementId owner) {}
     *
     * The record's implicit component accessors, canonical constructor, and equals/hashCode are written out. Only
     * the members this slice actually uses have equals/hashCode; the record would have generated all three plus
     * toString — the mechanical part of the cost.
     */
    public static final class Claim {

        private final ModelElementId target;
        private final String feature;
        private final ModelElementId owner;

        public Claim(ModelElementId target, String feature, ModelElementId owner) {
            this.target = target;
            this.feature = feature;
            this.owner = owner;
        }

        public ModelElementId target() {
            return target;
        }

        public String feature() {
            return feature;
        }

        public ModelElementId owner() {
            return owner;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Claim)) {
                return false;
            }
            Claim other = (Claim) o;
            return Objects.equals(target, other.target)
                    && Objects.equals(feature, other.feature)
                    && Objects.equals(owner, other.owner);
        }

        @Override
        public int hashCode() {
            return Objects.hash(target, feature, owner);
        }

        @Override
        public String toString() {
            return "Claim[target=" + target + ", feature=" + feature + ", owner=" + owner + "]";
        }
    }

    /** The opposite-endpoint claims of an operation's primitives; empty unless the opposite dimension is enabled. */
    public static List<Claim> claims(List<Operation> primitives, Set<String> singleValuedOpposites) {
        if (singleValuedOpposites.isEmpty()) {
            return new ArrayList<Claim>();
        }
        List<Claim> claims = new ArrayList<Claim>();
        for (Operation p : primitives) {
            /*
             * DOWN-LEVEL — pattern matching in instanceof (Java 16), three sites in this loop.
             * Original: `if (!(p instanceof ReferenceOperation ref) || !ref.bidirectional() ...)` etc.
             * Each `instanceof T name` binding becomes an `instanceof T` test plus a `(T) p` cast into a local.
             */
            if (!(p instanceof ReferenceOperation) || p instanceof ReferenceMoveOperation) {
                continue; // a move leaves the opposite endpoint unchanged
            }
            ReferenceOperation ref = (ReferenceOperation) p;
            if (!ref.bidirectional()) {
                continue;
            }
            String opposite = ref.oppositeFeature();
            if (opposite == null || !singleValuedOpposites.contains(opposite)) {
                continue;
            }
            ModelElementId owner = ref.modelElementId();
            if (p instanceof SingleReferenceOperation) {
                SingleReferenceOperation s = (SingleReferenceOperation) p;
                if (s.newValue() != null) {
                    claims.add(new Claim(s.newValue(), opposite, owner));   // new.opp = owner
                }
                if (s.oldValue() != null) {
                    claims.add(new Claim(s.oldValue(), opposite, null));    // old.opp detached
                }
            } else if (p instanceof MultiReferenceOperation) {
                MultiReferenceOperation m = (MultiReferenceOperation) p;
                ModelElementId claimed = m.isAdd() ? owner : null; // add attaches to owner; remove detaches
                for (ModelElementId value : m.values()) {
                    claims.add(new Claim(value, opposite, claimed));
                }
            }
        }
        return claims;
    }

    /**
     * A HARD conflict when two ops force the same single-valued opposite endpoint to different owners — e.g.
     * {@code A.ref = B} (so {@code B.opp = A}) versus {@code C.ref = B} (so {@code B.opp = C}); a {@code null}
     * owner is a detach, so attach-vs-detach on the same endpoint contradicts too.
     */
    public static Severity conflict(List<Claim> local, List<Claim> incoming) {
        if (local.isEmpty() || incoming.isEmpty()) {
            return Severity.NONE;
        }
        for (Claim l : local) {
            for (Claim i : incoming) {
                if (l.target().equals(i.target()) && l.feature().equals(i.feature())
                        && !Objects.equals(l.owner(), i.owner())) {
                    return Severity.HARD;
                }
            }
        }
        return Severity.NONE;
    }

    /** The opposite conflict between two whole operations (composites flattened). Inert when the set is empty. */
    public static Severity conflict(Operation a, Operation b, Set<String> singleValuedOpposites) {
        if (singleValuedOpposites.isEmpty()) {
            return Severity.NONE;
        }
        List<Claim> local = claims(ReservationIndex.flatten(a), singleValuedOpposites);
        if (local.isEmpty()) {
            return Severity.NONE;
        }
        return conflict(local, claims(ReservationIndex.flatten(b), singleValuedOpposites));
    }
}
