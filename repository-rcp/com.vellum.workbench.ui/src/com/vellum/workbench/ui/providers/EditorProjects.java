package com.vellum.workbench.ui.providers;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.eclipse.ui.IWorkbenchPart;

/**
 * Which Vellum project an editor is showing, for anything in the workbench that follows editors.
 *
 * <p>An editor this workbench built says so itself ({@link WorkspaceViewEditor#editingProjectId}). A generated EMF
 * editor cannot: its input is a {@code vellum:} URI, which only the EMF layer can read, and this bundle does not depend
 * on that layer. So the EMF layer installs a resolver here at start-up, the same shape as {@code ElementTypeIcons}, and
 * a part answered by neither is in no Vellum project.
 */
public final class EditorProjects {

    private static final List<Function<IWorkbenchPart, String>> RESOLVERS = new CopyOnWriteArrayList<>();

    private EditorProjects() {
    }

    /** The project {@code part} is showing, or {@code null}. */
    public static String projectOf(IWorkbenchPart part) {
        if (part instanceof WorkspaceViewEditor editor && editor.editingProjectId() != null) {
            return editor.editingProjectId();
        }
        for (Function<IWorkbenchPart, String> resolver : RESOLVERS) {
            String projectId = resolver.apply(part);
            if (projectId != null) {
                return projectId;
            }
        }
        return null;
    }

    /** Adds a way to tell which project a part shows; the handle removes it. */
    public static AutoCloseable addResolver(Function<IWorkbenchPart, String> resolver) {
        RESOLVERS.add(resolver);
        return () -> RESOLVERS.remove(resolver);
    }
}
