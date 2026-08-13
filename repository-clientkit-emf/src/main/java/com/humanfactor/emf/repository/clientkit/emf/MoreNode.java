package com.humanfactor.emf.repository.clientkit.emf;

/**
 * A synthetic tree node standing for the not-yet-revealed tail of a large child list (see {@link LazyTreeModel}).
 * Shown as the last child of a node whose real children exceed the current window; activating it reveals the next
 * window. It exists so a node never holds more than a page of real children at once — the native tree does work
 * proportional to a node's sibling count on every item update, so an unbounded flat list makes scrolling crawl.
 *
 * @param parent    the model element whose children are being paged
 * @param remaining how many real children are still hidden behind this node
 */
public record MoreNode(Object parent, int remaining) {
}
