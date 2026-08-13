package com.humanfactor.emf.repository.clientkit.emf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.eclipse.emf.common.util.URI;

/**
 * Remembers the dynamic {@code .ecore} metamodels a user registered, so they survive across sessions (drill-down
 * {@code vellum-rcp-emf-onboarding.md} §2): the Register-Metamodel action records each loaded {@code .ecore} path
 * here, and a start-up pass {@link #reload}s them into the {@link MetamodelRegistry} so models of those metamodels
 * open without re-registering. A newline-delimited list of absolute paths at a fixed file (the RCP binding points it
 * at the plugin state location); SWT/Eclipse-free and headless-testable.
 *
 * <p>Persistence is best-effort and self-healing: a path whose {@code .ecore} is gone or no longer loads is dropped
 * on {@link #reload}, and an unwritable location simply loses the memory rather than failing. Synchronized, so the
 * shared workbench store is safe to use from the start-up background thread and the UI thread at once.
 */
public final class MetamodelStore {

    private final Path file;

    public MetamodelStore(Path file) {
        this.file = Objects.requireNonNull(file, "file");
    }

    /** The stored {@code .ecore} file paths in insertion order; empty when none or unreadable. */
    public synchronized Set<String> paths() {
        Set<String> paths = new LinkedHashSet<>();
        if (Files.isRegularFile(file)) {
            try {
                for (String line : Files.readAllLines(file)) {
                    String path = line.strip();
                    if (!path.isEmpty()) {
                        paths.add(path);
                    }
                }
            } catch (IOException unreadable) {
                return new LinkedHashSet<>(); // treat a corrupt/unreadable list as empty
            }
        }
        return paths;
    }

    /** Records an {@code .ecore} path (idempotent) and persists. */
    public synchronized void add(String ecorePath) {
        Objects.requireNonNull(ecorePath, "ecorePath");
        Set<String> paths = paths();
        if (paths.add(ecorePath.strip())) {
            writeAll(paths);
        }
    }

    /** Forgets an {@code .ecore} path and persists. */
    public synchronized void remove(String ecorePath) {
        Objects.requireNonNull(ecorePath, "ecorePath");
        Set<String> paths = paths();
        if (paths.remove(ecorePath.strip())) {
            writeAll(paths);
        }
    }

    /**
     * Re-registers every stored metamodel into {@code registry}, dropping any whose {@code .ecore} is missing or
     * fails to load and re-persisting the pruned set, so the list self-heals. Returns the paths (re)loaded.
     */
    public synchronized Set<String> reload(MetamodelRegistry registry) {
        Objects.requireNonNull(registry, "registry");
        Set<String> stored = paths();
        Set<String> loaded = new LinkedHashSet<>();
        for (String path : stored) {
            if (Files.isRegularFile(Path.of(path))) {
                try {
                    registry.load(URI.createFileURI(path));
                    loaded.add(path);
                } catch (RuntimeException broken) {
                    // drop a metamodel that no longer loads (renamed types, bad file) rather than failing start-up
                }
            }
        }
        if (!loaded.equals(stored)) {
            writeAll(loaded);
        }
        return loaded;
    }

    private void writeAll(Set<String> paths) {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(file, List.copyOf(paths));
        } catch (IOException unwritable) {
            // best-effort — an unwritable location loses the memory of registered metamodels, nothing more
        }
    }
}
