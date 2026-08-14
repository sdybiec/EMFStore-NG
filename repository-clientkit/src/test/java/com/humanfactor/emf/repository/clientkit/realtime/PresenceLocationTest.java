package com.humanfactor.emf.repository.clientkit.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.ModelElementId;
import org.junit.jupiter.api.Test;

/**
 * The typed view of the opaque presence pointer (design note {@code presence-websocket-channel.md}, character-level
 * cursors): element / caret / selection encode into and parse back out of one {@code structureNode} string, losslessly
 * — including for element ids that themselves contain {@code '#'} or a suffix that is not a caret spec.
 */
class PresenceLocationTest {

    private static final ModelElementId E = ModelElementId.fromString("elem-1");

    @Test
    void elementLevelHasNoCaret() {
        PresenceLocation loc = PresenceLocation.element(E);
        assertFalse(loc.hasCaret());
        assertFalse(loc.hasSelection());
        assertEquals(E, loc.element());
        assertEquals("elem-1", loc.toPointer().value(), "an element-level pointer is just the element id");
    }

    @Test
    void aCaretEncodesAsElementHashOffset() {
        PresenceLocation loc = PresenceLocation.caret(E, 42);
        assertTrue(loc.hasCaret());
        assertFalse(loc.hasSelection());
        assertEquals(42, loc.caret());
        assertEquals("elem-1#42", loc.toPointer().value());
    }

    @Test
    void aSelectionEncodesAsElementHashMarkDashCaret() {
        PresenceLocation loc = PresenceLocation.selection(E, 10, 25);
        assertTrue(loc.hasCaret());
        assertTrue(loc.hasSelection());
        assertEquals(25, loc.caret());
        assertEquals(10, loc.mark());
        assertEquals(10, loc.selectionStart());
        assertEquals(25, loc.selectionEnd());
        assertEquals("elem-1#10-25", loc.toPointer().value());
    }

    @Test
    void aBackwardSelectionKeepsCaretAndMarkButOrdersTheRange() {
        PresenceLocation loc = PresenceLocation.selection(E, 25, 10); // caret before its anchor
        assertEquals(10, loc.caret());
        assertEquals(25, loc.mark());
        assertEquals(10, loc.selectionStart());
        assertEquals(25, loc.selectionEnd());
        assertEquals("elem-1#25-10", loc.toPointer().value());
    }

    @Test
    void parseRoundTripsEveryForm() {
        assertEquals(PresenceLocation.element(E), PresenceLocation.parse(PresenceLocation.element(E).toPointer()));
        assertEquals(PresenceLocation.caret(E, 7), PresenceLocation.parse(PresenceLocation.caret(E, 7).toPointer()));
        assertEquals(PresenceLocation.selection(E, 3, 9),
                PresenceLocation.parse(PresenceLocation.selection(E, 3, 9).toPointer()));
    }

    @Test
    void parseTreatsANonCaretSuffixAsPartOfTheElementId() {
        // A real id might contain '#' (or a suffix that is not digits); it must parse back as a bare element.
        PresenceLocation loc = PresenceLocation.parse("weird#id");
        assertFalse(loc.hasCaret());
        assertEquals("weird#id", loc.element().value());
        assertEquals("weird#id", loc.toPointer().value(), "round trip is lossless for a '#'-bearing id");
    }

    @Test
    void parseTreatsAPartialCaretSpecAsPartOfTheElementId() {
        PresenceLocation loc = PresenceLocation.parse("elem#12-"); // trailing dash, not a full range
        assertFalse(loc.hasCaret());
        assertEquals("elem#12-", loc.element().value());
    }

    @Test
    void parseWithATrailingHashOrLeadingHashIsElementLevel() {
        assertEquals("elem#", PresenceLocation.parse("elem#").element().value());
        assertEquals("#elem", PresenceLocation.parse("#elem").element().value());
    }

    @Test
    void anIdWithAHashAndACaretParsesOnTheLastHash() {
        PresenceLocation loc = PresenceLocation.parse("ns#type#88");
        assertTrue(loc.hasCaret());
        assertEquals(88, loc.caret());
        assertEquals("ns#type", loc.element().value(), "the caret splits on the LAST '#'");
    }

    @Test
    void negativeOffsetsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> PresenceLocation.caret(E, -1));
        assertThrows(IllegalArgumentException.class, () -> PresenceLocation.selection(E, -1, 5));
        assertThrows(IllegalArgumentException.class, () -> PresenceLocation.selection(E, 5, -1));
    }
}
