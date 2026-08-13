package com.humanfactor.emf.repository.clientkit.emf;

/**
 * A flat paging affordance: a single <em>leaf sibling</em> that sits in the last slot of a container whose child list
 * has been revealed only up to its {@linkplain LazyTreeModel#DEFAULT_WINDOW window}. It carries the container it
 * belongs to and how many of the container's real children remain unrevealed, so a label provider can render it (for
 * example "{@code 5,000 more…}") and {@link LazyTreeModel#revealMore} can extend that container's window in place.
 *
 * <p>It is deliberately <em>not</em> a nested branch: activating it does not create a child level, it widens the
 * container's own reveal window so the next batch of children appear as direct children at their natural indices. The
 * tree therefore keeps mirroring the model's containment structure exactly — the {@code ShowMore} is the only synthetic
 * node, and it disappears once the container is fully revealed.
 *
 * @param container the tree element (a {@code Resource} input or an {@code EObject}) whose children this continues
 * @param remaining how many of {@code container}'s real children are not yet revealed (always {@code > 0} when shown)
 */
public record ShowMore(Object container, int remaining) {
}
