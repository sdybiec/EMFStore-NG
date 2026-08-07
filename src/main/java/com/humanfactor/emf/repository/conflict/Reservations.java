package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The built-in reservation vocabulary — each a {@link Reservation} carrying its own conflict semantics, so the
 * detector never switches on a fixed set of dimensions. Grouped here for cohesion; developers add their own kinds
 * as top-level types elsewhere (see {@link ReservationConflictDetector#withContributor}).
 */
final class Reservations {

    private Reservations() {
    }

    /** How a multi-valued reference operation touches a referenced element. */
    enum RefKind { ADD, REMOVE, MOVE }

    /** Whether an operation asserts an element's existence or merely uses it — a delete-vs-use collision is hard. */
    enum ExistenceRole { DELETE, USE }

    /** Element existence (spec §8.4): deleting an element the other side uses is a hard conflict. */
    record Existence(ModelElementId element, ExistenceRole role) implements Reservation {
        @Override
        public Severity conflictsWith(Reservation other) {
            return other instanceof Existence e && e.element.equals(element) && e.role != role
                    ? Severity.HARD : Severity.NONE; // one DELETE + one USE of the same element
        }

        @Override
        public List<Object> keys() {
            return List.of(element);
        }
    }

    /** A single-valued attribute/reference slot (spec §8.4): same slot + op type, different value → hard. */
    record Slot(ModelElementId element, String feature, Class<?> opType, Object value) implements Reservation {
        @Override
        public Severity conflictsWith(Reservation other) {
            return other instanceof Slot s && s.element.equals(element) && s.feature.equals(feature)
                    && s.opType == opType && !Objects.equals(s.value, value)
                    ? Severity.HARD : Severity.NONE;
        }

        @Override
        public List<Object> keys() {
            return List.of(element);
        }
    }

    /** A multi-valued reference edit (spec §8.5): resolved through the reference-index tables, order-relax included. */
    record MultiReference(ModelElementId element, String feature, RefKind kind,
                          Set<ModelElementId> targets, boolean ordered) implements Reservation {
        @Override
        public Severity conflictsWith(Reservation other) {
            if (!(other instanceof MultiReference m) || !m.element.equals(element) || !m.feature.equals(feature)) {
                return Severity.NONE;
            }
            boolean sharesTarget = !Collections.disjoint(targets, m.targets);
            Severity structural;
            if (sharesTarget) { // Table 1 — same referenced element on both sides
                if (isPair(kind, m.kind, RefKind.ADD, RefKind.REMOVE)) {
                    structural = Severity.HARD;
                } else if (kind != RefKind.REMOVE && m.kind != RefKind.REMOVE) {
                    structural = Severity.SOFT;
                } else {
                    structural = Severity.NONE;
                }
            } else { // Table 2 — different referenced elements: only remove/remove is order-independent
                structural = (kind == RefKind.REMOVE && m.kind == RefKind.REMOVE) ? Severity.NONE : Severity.SOFT;
            }
            return structural == Severity.SOFT && !ordered ? Severity.NONE : structural; // order-relax
        }

        @Override
        public List<Object> keys() {
            List<Object> keys = new ArrayList<>(targets.size() + 1);
            keys.add(element);
            keys.addAll(targets);
            return keys;
        }

        private static boolean isPair(RefKind a, RefKind b, RefKind x, RefKind y) {
            return (a == x && b == y) || (a == y && b == x);
        }
    }

    /**
     * A many-valued attribute edit (spec §8.5) — the datatype analogue of {@link MultiReference}. Same
     * {@code (element, feature)} and the same §8.5 index tables over datatype <em>values</em> (not element ids):
     * add-vs-remove of the same value is hard, ordering overlaps are soft (relaxed to none for an unordered
     * attribute), and remove/remove never conflicts. Partitioned by {@code (element, feature)} so only edits to
     * the same attribute are ever candidates.
     */
    record MultiAttribute(ModelElementId element, String feature, RefKind kind,
                          Set<Object> values, boolean ordered) implements Reservation {
        @Override
        public Severity conflictsWith(Reservation other) {
            if (!(other instanceof MultiAttribute m) || !m.element.equals(element) || !m.feature.equals(feature)) {
                return Severity.NONE;
            }
            Severity structural;
            if (!Collections.disjoint(values, m.values)) { // Table 1 — same value on both sides
                if (isPair(kind, m.kind, RefKind.ADD, RefKind.REMOVE)) {
                    structural = Severity.HARD;
                } else if (kind != RefKind.REMOVE && m.kind != RefKind.REMOVE) {
                    structural = Severity.SOFT;
                } else {
                    structural = Severity.NONE;
                }
            } else { // Table 2 — different values: only remove/remove is order-independent
                structural = (kind == RefKind.REMOVE && m.kind == RefKind.REMOVE) ? Severity.NONE : Severity.SOFT;
            }
            return structural == Severity.SOFT && !ordered ? Severity.NONE : structural; // order-relax
        }

        @Override
        public List<Object> keys() {
            return List.of(new AttrPartition(element, feature));
        }

        private record AttrPartition(ModelElementId element, String feature) {}

        private static boolean isPair(RefKind a, RefKind b, RefKind x, RefKind y) {
            return (a == x && b == y) || (a == y && b == x);
        }
    }

    /** Keyed uniqueness (spec §8.5): two different elements added under the same key into a keyed feature → hard. */
    record KeyUniqueness(String feature, Object key, ModelElementId element) implements Reservation {
        @Override
        public Severity conflictsWith(Reservation other) {
            return other instanceof KeyUniqueness k && k.feature.equals(feature) && Objects.equals(k.key, key)
                    && !k.element.equals(element)
                    ? Severity.HARD : Severity.NONE;
        }

        @Override
        public List<Object> keys() {
            return List.of(new Partition(feature, key));
        }

        private record Partition(String feature, Object key) {}
    }

    /**
     * A map-entry slot (spec §8.4, EMap): two operations that set the <em>same</em> {@code (element, feature, key)}
     * to <em>different</em> resulting values contradict — a keyed analogue of {@link Slot}. The value is the
     * operation's resulting cell (a {@code MapValue}, or {@code null} for a removal), so put-vs-remove and two
     * differing puts are both hard, while identical puts (or two removes) agree.
     */
    record MapKey(ModelElementId element, String feature, Object key, Object value) implements Reservation {
        @Override
        public Severity conflictsWith(Reservation other) {
            return other instanceof MapKey m && m.element.equals(element) && m.feature.equals(feature)
                    && Objects.equals(m.key, key) && !Objects.equals(m.value, value)
                    ? Severity.HARD : Severity.NONE;
        }

        @Override
        public List<Object> keys() {
            return List.of(new MapPartition(element, feature, key));
        }

        private record MapPartition(ModelElementId element, String feature, Object key) {}
    }

    /** The opposite endpoint of a bidirectional edit (spec §8.5): same endpoint forced to different owners → hard. */
    record Opposite(ModelElementId target, String feature, ModelElementId owner) implements Reservation {
        @Override
        public Severity conflictsWith(Reservation other) {
            return other instanceof Opposite o && o.target.equals(target) && o.feature.equals(feature)
                    && !Objects.equals(o.owner, owner)
                    ? Severity.HARD : Severity.NONE;
        }

        @Override
        public List<Object> keys() {
            return List.of(target);
        }
    }

    /** The containment slot: an element has one container, so attaching it to two different containers → hard. */
    record Container(ModelElementId child, ModelElementId container) implements Reservation {
        @Override
        public Severity conflictsWith(Reservation other) {
            return other instanceof Container c && c.child.equals(child) && !Objects.equals(c.container, container)
                    ? Severity.HARD : Severity.NONE;
        }

        @Override
        public List<Object> keys() {
            return List.of(new ContainerKey(child));
        }

        private record ContainerKey(ModelElementId child) {}
    }
}
