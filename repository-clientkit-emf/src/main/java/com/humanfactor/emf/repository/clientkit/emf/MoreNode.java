package com.humanfactor.emf.repository.clientkit.emf;

/**
 * A synthetic, <em>expandable</em> tree node standing for the not-yet-revealed tail of a large child list (see
 * {@link LazyTreeModel}). It appears as the last child of a node whose real children exceed one window, and it is a
 * branch, not a leaf: expanding it reveals the next window of real children plus — if children still remain — a
 * deeper {@code MoreNode} for the rest. Chaining the tail this way keeps <em>every</em> node bounded to at most one
 * window of children, so the native tree's per-node cost stays flat no matter how deep the user pages. (Growing a
 * single node's window instead would rebuild an ever-larger flat list and make paging quadratic.)
 *
 * @param owner     the model element ({@code Resource} or {@code EObject}) whose children are being paged
 * @param offset    the index into {@code owner}'s children where this chunk's window starts
 * @param remaining how many real children are hidden from {@code offset} onward — what the "N more…" label shows
 */
public record MoreNode(Object owner, int offset, int remaining) {
}
