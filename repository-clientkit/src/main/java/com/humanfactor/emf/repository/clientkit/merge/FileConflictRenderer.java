package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.model.Project;
import java.util.Locale;
import java.util.Objects;

/**
 * A {@link DecisionRenderer} that labels a file-attachment conflict as a choose-side <em>file</em> row — the
 * attachment name plus each side's short content hash and size — instead of raw {@code blobHash} op text
 * (drill-down {@code vellum-rcp-file-attachments.md} §8). Composes with the ordinary renderer: any decision that is
 * not a two-sided {@code blobHash} collision on a {@code File} node is delegated to {@code fallback}, so a mixed
 * merge (some model conflicts, some file conflicts) renders each row appropriately.
 *
 * <p>Element-aware, so it needs the project to resolve the {@code File} node's name and current size — the same
 * project the {@code MergeSession}'s {@code ConflictInbox} was computed against.
 */
public final class FileConflictRenderer implements DecisionRenderer {

    private final Project project;
    private final DecisionRenderer fallback;

    /** Uses the basic op-text renderer for non-file decisions. */
    public FileConflictRenderer(Project project) {
        this(project, DecisionRenderer.basic());
    }

    public FileConflictRenderer(Project project, DecisionRenderer fallback) {
        this.project = Objects.requireNonNull(project, "project");
        this.fallback = Objects.requireNonNull(fallback, "fallback");
    }

    @Override
    public String render(Decision decision) {
        return FileConflicts.detect(decision, project).map(FileConflictRenderer::label)
                .orElseGet(() -> fallback.render(decision));
    }

    private static String label(FileConflict conflict) {
        return conflict.name()
                + " — yours " + conflict.shortLocalHash() + " (" + humanBytes(conflict.localSize()) + ")"
                + " vs incoming " + conflict.shortIncomingHash() + " (" + humanBytes(conflict.incomingSize()) + ")";
    }

    /** A compact, human-readable byte count (B / KB / MB / GB), rounded to one decimal above a kilobyte. */
    static String humanBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.ROOT, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(Locale.ROOT, "%.1f MB", mb);
        }
        return String.format(Locale.ROOT, "%.1f GB", mb / 1024.0);
    }
}
