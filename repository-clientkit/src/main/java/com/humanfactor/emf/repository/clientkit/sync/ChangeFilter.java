package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;
import java.util.Locale;

/**
 * Filters a change tree by a text query for the Commit / Update / Compare dialogs (drill-down
 * {@code vellum-rcp-commit-update-dialogs.md} §2). A top-level operation is kept when its own rendered label, the name
 * of the element it acts on, or <em>any</em> descendant operation matches the query (case-insensitively) — so a match
 * deep inside a composite keeps the composite. Survivors are shown with their full subtree.
 *
 * <p>Filtering the model (and re-feeding the survivors to the tree) is how a <b>lazy/virtual</b> tree filters — a JFace
 * {@code ViewerFilter} does not work with an {@code ILazyTreeContentProvider}. SWT-free and unit-tested; the query text
 * is matched against exactly what {@link ElementAwareOperationRenderer} renders, so what you filter is what you see.
 */
public final class ChangeFilter {

    private ChangeFilter() {
    }

    /** The roots to show for {@code query}: all of them when it is blank, else those whose subtree matches. */
    public static List<AbstractOperation> apply(List<AbstractOperation> roots, String query, NameResolver names) {
        if (query == null || query.isBlank()) {
            return roots;
        }
        String needle = query.toLowerCase(Locale.ROOT);
        OperationRenderer renderer = new ElementAwareOperationRenderer(names);
        return roots.stream().filter(op -> matches(op, needle, renderer, names)).toList();
    }

    private static boolean matches(AbstractOperation op, String needle, OperationRenderer renderer, NameResolver names) {
        if (contains(renderer.label(op), needle)) {
            return true;
        }
        if (op.modelElementId() != null && contains(names.nameOf(op.modelElementId()), needle)) {
            return true;
        }
        for (AbstractOperation sub : op.subOperations()) {
            if (matches(sub, needle, renderer, names)) {
                return true;
            }
        }
        return false;
    }

    private static boolean contains(String haystack, String lowercaseNeedle) {
        return haystack != null && haystack.toLowerCase(Locale.ROOT).contains(lowercaseNeedle);
    }
}
