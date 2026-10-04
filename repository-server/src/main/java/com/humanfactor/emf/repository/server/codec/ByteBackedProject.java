package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.model.ModelElementId;

/**
 * A project that can hand over an unchanged element's <b>encoded bytes</b> instead of its object — the capability
 * {@code writeProject} probes for so it can copy an element forward rather than re-encode it (ADR 0017 §4.1).
 *
 * <p>This is sound because of fact 1 of that ADR's §2, which was read out of the format rather than assumed:
 * {@code writeElement} writes an element's id, type, attributes, references, maps, feature maps and multi-valued
 * attributes with the value inline, and there is no string table, no offset table and no back-reference anywhere
 * in the body. <b>An element's bytes depend on nothing outside the element</b>, so the same bytes in a new blob
 * are the same element.
 *
 * <h2>Optional by construction</h2>
 *
 * The encoder falls back to the generic walk for any {@code Project} that does not offer this, so correctness
 * never depends on the fast path existing — and the guard that matters is not that the fast path works but that
 * the two paths produce <b>byte-identical blobs</b>. A copy-forward that drifted by one byte would store a blob
 * that still decodes, just to something else, which is the shape of damage this whole line of work keeps meeting.
 */
public interface ByteBackedProject {

    /** The blob the unchanged elements' bytes live in. Never copied; never modified. */
    byte[] bytes();

    /**
     * Whether {@code id}'s element is still exactly what {@link #bytes()} holds for it.
     *
     * <p>False for anything created, edited or removed since the base — and, crucially, false for an element that
     * has merely been <em>handed out</em>, because the caller may have mutated it in place and this cannot know.
     * Erring that way costs a re-encode; erring the other way stores the old bytes for an edited element.
     */
    boolean unchangedFromBase(ModelElementId id);

    /** Where {@code id}'s element starts in {@link #bytes()}; only meaningful when {@link #unchangedFromBase}. */
    int baseOffsetOf(ModelElementId id);

    /** How long {@code id}'s element is in {@link #bytes()}; only meaningful when {@link #unchangedFromBase}. */
    int baseLengthOf(ModelElementId id);
}
