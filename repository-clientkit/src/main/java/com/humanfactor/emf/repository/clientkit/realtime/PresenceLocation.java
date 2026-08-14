package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.model.ModelElementId;
import java.util.Objects;

/**
 * Where a peer is, to character precision (design note {@code presence-websocket-channel.md}, character-level cursors) —
 * a structure {@code element} and, optionally, a text {@code caret} within it (and a selection range when the caret and
 * its {@code mark} differ). It is the typed view of the presence {@code structureNode}, which is an <b>opaque pointer</b>
 * the server never interprets: the caret is encoded <em>into</em> that same pointer string, so refining presence from
 * element-level to caret-level needs no wire, hub, or relay change — only the client parses the finer form. This keeps
 * the "push pointers, never payloads" rule (a caret is a location, not model content).
 *
 * <p>The wire form is {@code element}, {@code element#caret}, or {@code element#mark-caret}. An element id that itself
 * contains {@code '#'} (or a suffix that is not a caret spec) is parsed back as a bare element with no caret, so a
 * round trip is lossless for every real id.
 */
public final class PresenceLocation {

    private static final int NONE = -1;

    private final ModelElementId element;
    private final int caret; // NONE ⇒ element-level (no caret)
    private final int mark;  // the other end of the selection; == caret when there is no selection

    private PresenceLocation(ModelElementId element, int caret, int mark) {
        this.element = Objects.requireNonNull(element, "element");
        this.caret = caret;
        this.mark = mark;
    }

    /** Element-level presence: on {@code element}, at no particular character. */
    public static PresenceLocation element(ModelElementId element) {
        return new PresenceLocation(element, NONE, NONE);
    }

    /** A caret at character offset {@code caret} within {@code element} (no selection). */
    public static PresenceLocation caret(ModelElementId element, int caret) {
        if (caret < 0) {
            throw new IllegalArgumentException("caret must be >= 0: " + caret);
        }
        return new PresenceLocation(element, caret, caret);
    }

    /** A selection from {@code mark} to {@code caret} within {@code element} (the caret is the moving end). */
    public static PresenceLocation selection(ModelElementId element, int mark, int caret) {
        if (mark < 0 || caret < 0) {
            throw new IllegalArgumentException("selection offsets must be >= 0: " + mark + ", " + caret);
        }
        return new PresenceLocation(element, caret, mark);
    }

    /** Parse the opaque pointer a {@link Presence} carries into its element and (optional) caret/selection. */
    public static PresenceLocation parse(ModelElementId structureNode) {
        return parse(Objects.requireNonNull(structureNode, "structureNode").value());
    }

    /** Parse an opaque pointer string; a suffix that is not a caret spec is treated as part of the element id. */
    public static PresenceLocation parse(String pointer) {
        Objects.requireNonNull(pointer, "pointer");
        int hash = pointer.lastIndexOf('#');
        if (hash <= 0 || hash == pointer.length() - 1) {
            return element(ModelElementId.fromString(pointer)); // no '#', leading '#', or empty suffix ⇒ element-level
        }
        String head = pointer.substring(0, hash);
        String suffix = pointer.substring(hash + 1);
        int dash = suffix.indexOf('-');
        try {
            if (dash < 0) {
                return caret(ModelElementId.fromString(head), Integer.parseInt(suffix));
            }
            int mark = Integer.parseInt(suffix.substring(0, dash));
            int caret = Integer.parseInt(suffix.substring(dash + 1));
            return selection(ModelElementId.fromString(head), mark, caret);
        } catch (NumberFormatException notACaretSpec) {
            return element(ModelElementId.fromString(pointer)); // the '#' belongs to the element id
        }
    }

    /** Encode this location back into the opaque pointer a channel announces. */
    public ModelElementId toPointer() {
        if (caret == NONE) {
            return element;
        }
        String value = mark == caret
                ? element.value() + "#" + caret
                : element.value() + "#" + mark + "-" + caret;
        return ModelElementId.fromString(value);
    }

    /** The structure element this location is within. */
    public ModelElementId element() {
        return element;
    }

    /** Whether a caret (character offset) is present; {@code false} for element-level presence. */
    public boolean hasCaret() {
        return caret != NONE;
    }

    /** The caret's character offset; only meaningful when {@link #hasCaret()}. */
    public int caret() {
        return caret;
    }

    /** Whether the caret spans a non-empty selection (its {@code mark} differs from the caret). */
    public boolean hasSelection() {
        return hasCaret() && mark != caret;
    }

    /** The other (anchored) end of the selection; equals {@link #caret()} when there is no selection. */
    public int mark() {
        return mark;
    }

    /** The lower offset of the selection (or the caret when there is none); only meaningful when {@link #hasCaret()}. */
    public int selectionStart() {
        return Math.min(mark, caret);
    }

    /** The higher offset of the selection (or the caret when there is none); only meaningful when {@link #hasCaret()}. */
    public int selectionEnd() {
        return Math.max(mark, caret);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof PresenceLocation other
                && caret == other.caret
                && mark == other.mark
                && element.equals(other.element);
    }

    @Override
    public int hashCode() {
        return Objects.hash(element, caret, mark);
    }

    @Override
    public String toString() {
        return "PresenceLocation[" + toPointer().value() + "]";
    }
}
