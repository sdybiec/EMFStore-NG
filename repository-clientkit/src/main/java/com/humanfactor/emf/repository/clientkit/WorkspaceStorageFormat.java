package com.humanfactor.emf.repository.clientkit;

/**
 * Presentation-neutral formatting for the {@link WorkspaceStorageReport} (ADR&nbsp;0016) — the shared, SWT-free half of
 * a "manage local data" screen, so the same wording renders in the RCP workbench view and any other Java client, and so
 * the formatting is unit-testable without a display. The web kit carries the equivalent {@code formatBytes} /
 * row-labelling in TypeScript; this keeps the desktop side from re-deriving it per view.
 *
 * <p>Pure functions over the kit's usage records — no state, no I/O. The RCP {@code ManageLocalDataView} composes these
 * into its table and summary label; the {@link WorkspaceAdmin} owns the actual inspect/reset behaviour.
 */
public final class WorkspaceStorageFormat {

    private WorkspaceStorageFormat() {
    }

    private static final String[] UNITS = {"KB", "MB", "GB", "TB"};

    /**
     * A human byte count with a binary (1&nbsp;KB&nbsp;=&nbsp;1024) scale, mirroring the SPA's {@code formatBytes}: bytes
     * below 1&nbsp;KB read as {@code "N B"}; larger values carry one decimal place until they reach double digits, then
     * none ({@code "512 B"}, {@code "2.0 KB"}, {@code "5.0 MB"}, {@code "12 MB"}). Negative inputs clamp to zero.
     */
    public static String humanBytes(long bytes) {
        if (bytes < 1024) {
            return Math.max(0L, bytes) + " B";
        }
        double value = bytes / 1024.0;
        int unit = 0;
        while (value >= 1024 && unit < UNITS.length - 1) {
            value /= 1024;
            unit++;
        }
        String number = value < 10 ? String.format("%.1f", value) : String.valueOf(Math.round(value));
        return number + " " + UNITS[unit];
    }

    /**
     * The per-project "unsynced work" label for a usage row: {@code "—"} for a project that is not materialized (a peek
     * cannot count a closed project's edits), {@code "clean"} for an open project with none, else a pluralized pending
     * count ({@code "1 pending edit"} / {@code "3 pending edits"}).
     */
    public static String pendingLabel(WorkspaceUsage usage) {
        if (!usage.open()) {
            return "—";
        }
        int pending = usage.pendingOperations();
        if (pending == 0) {
            return "clean";
        }
        return pending + (pending == 1 ? " pending edit" : " pending edits");
    }

    /**
     * A one-line summary for the panel header: the project count, the total uncommitted edits across open projects, and
     * the attachment cache footprint — e.g. {@code "2 projects · 3 pending edits · 1.5 MB cached"}. {@code blobCacheBytes}
     * is passed explicitly because the desktop caches attachments per project space, so the caller sums the live total.
     */
    public static String summary(WorkspaceStorageReport report, long blobCacheBytes) {
        int projects = report.projectCount();
        int pending = report.totalPendingOperations();
        return plural(projects, "project", "projects")
                + " · " + plural(pending, "pending edit", "pending edits")
                + " · " + humanBytes(blobCacheBytes) + " cached";
    }

    private static String plural(int count, String one, String many) {
        return count + " " + (count == 1 ? one : many);
    }
}
