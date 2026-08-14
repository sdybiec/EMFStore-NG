package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Resolves a {@link ModelElementId} to a human display name for the change trees (drill-down
 * {@code vellum-rcp-commit-update-dialogs.md} §2) — the piece that turns {@code AttributeOperation on 3f2a…} into
 * "Set name in <b>Employee Jochen Krause</b>". A display name is the element's {@code type} plus its {@code name}
 * attribute ("Employee Jochen Krause"), falling back to {@code type} + a short id, then a short id, then "?".
 *
 * <p>The tricky case is a <b>deleted</b> element: it is gone from the local project, but its state was captured in the
 * {@link CreateDeleteOperation}, so {@link #withCapturedElements} layers those captured names over a project resolver.
 * SWT-free and unit-tested; the (authored-not-compiled) RCP only consumes the strings.
 */
@FunctionalInterface
public interface NameResolver {

    /** A display name for {@code id} (never null); "?" for a null id. */
    String nameOf(ModelElementId id);

    /** The trivial resolver: an element's raw id. The default a {@code SyncGateway} returns off the fleet. */
    static NameResolver byId() {
        return id -> id == null ? "?" : id.value();
    }

    /** Resolve against a local {@link Project}: {@code type name} for a contained element, else a short id. */
    static NameResolver forProject(Project project) {
        return id -> {
            if (id == null) {
                return "?";
            }
            if (project != null && project.contains(id)) {
                return display(project.element(id));
            }
            return shortId(id);
        };
    }

    /**
     * A resolver that first uses the names captured in create/delete operations (recursively, including composites) so
     * a <b>deleted</b> element still resolves to its name, then falls back to {@code base}.
     */
    static NameResolver withCapturedElements(NameResolver base, List<AbstractOperation> ops) {
        Map<ModelElementId, String> captured = new HashMap<>();
        collectCaptured(ops, captured);
        if (captured.isEmpty()) {
            return base;
        }
        return id -> {
            String name = id == null ? null : captured.get(id);
            return name != null ? name : base.nameOf(id);
        };
    }

    private static void collectCaptured(List<AbstractOperation> ops, Map<ModelElementId, String> into) {
        for (AbstractOperation op : ops) {
            if (op instanceof CreateDeleteOperation createDelete) {
                for (ModelElement element : createDelete.elements()) {
                    into.putIfAbsent(element.id(), display(element));
                }
            }
            collectCaptured(op.subOperations(), into);
        }
    }

    /** "{@code type name}" — an element's type plus its name attribute (or a short id when it has no name). */
    private static String display(ModelElement element) {
        Object name = element.getAttribute("name");
        String base = name != null && !name.toString().isBlank() ? name.toString() : shortId(element.id());
        return element.type() + " " + base;
    }

    private static String shortId(ModelElementId id) {
        String value = id.value();
        return value.length() > 12 ? value.substring(0, 8) + "…" : value;
    }
}
