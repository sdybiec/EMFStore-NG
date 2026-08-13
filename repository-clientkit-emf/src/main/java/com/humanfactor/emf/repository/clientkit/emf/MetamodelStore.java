package com.humanfactor.emf.repository.clientkit.emf;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;

/**
 * Remembers the dynamic {@code .ecore} metamodels a user registered, so they survive across sessions (drill-down
 * {@code vellum-rcp-emf-onboarding.md} §2). On {@link #register} it <b>copies</b> the {@code .ecore} — and any sibling
 * {@code .ecore} it references — into its own directory (the RCP binding points that at the plugin state location), so
 * the registration keeps working even after the original file is moved or deleted. A start-up pass {@link #reload}s
 * the copies into a {@link MetamodelRegistry}.
 *
 * <p>Each registration lands in its own subdirectory (keyed by the source path, so re-registering the same file is
 * idempotent and different files never collide), keeping the primary and its referenced siblings together so a
 * multi-file metamodel's relative {@code href}s still resolve. The list of copied primaries is a newline-delimited
 * file in the store directory. Persistence is best-effort and self-healing — a copy that is gone or no longer loads is
 * dropped on {@link #reload}. SWT/Eclipse-free and headless-testable. Synchronized, so the shared workbench store is
 * safe to use from the start-up background thread and the UI thread at once.
 */
public final class MetamodelStore {

    private static final String LIST_FILE = "registered.list";

    private final Path directory;
    private final Path listFile;

    public MetamodelStore(Path directory) {
        this.directory = Objects.requireNonNull(directory, "directory");
        this.listFile = directory.resolve(LIST_FILE);
    }

    /**
     * Copies {@code sourceEcore} (and any {@code .ecore} it references) into this store and remembers it. Returns the
     * path of the copied primary {@code .ecore} — load <em>that</em> into the registry so this session uses the same
     * durable files a later session will.
     */
    public synchronized Path register(Path sourceEcore) {
        Path source = Objects.requireNonNull(sourceEcore, "sourceEcore").toAbsolutePath();
        Map<String, Path> sourcesByName = loadedEcoreFiles(source);
        Path targetDir = directory.resolve(subdirFor(source));
        try {
            Files.createDirectories(targetDir);
            for (Path file : sourcesByName.values()) {
                Files.copy(file, targetDir.resolve(file.getFileName().toString()),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException failed) {
            throw new UncheckedIOException("could not copy metamodel into " + targetDir, failed);
        }
        Path copiedPrimary = targetDir.resolve(source.getFileName().toString());
        Set<String> paths = paths();
        if (paths.add(copiedPrimary.toString())) {
            writeAll(paths);
        }
        return copiedPrimary;
    }

    /** The stored copied primary {@code .ecore} paths in insertion order; empty when none or unreadable. */
    public synchronized Set<String> paths() {
        Set<String> paths = new LinkedHashSet<>();
        if (Files.isRegularFile(listFile)) {
            try {
                for (String line : Files.readAllLines(listFile)) {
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

    /**
     * Re-registers every stored metamodel into {@code registry}, dropping any whose copy is missing or fails to load
     * and re-persisting the pruned set, so the list self-heals. Returns the paths (re)loaded.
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

    /** The source files of every {@code .ecore} the metamodel loads (the primary and its referenced siblings). */
    private static Map<String, Path> loadedEcoreFiles(Path source) {
        ResourceSet resourceSet = new EmfModelMapper().newResourceSet();
        resourceSet.getResource(URI.createFileURI(source.toString()), true);
        EcoreUtil.resolveAll(resourceSet); // pull in referenced .ecore resources (e.g. a Library's person.ecore)
        Map<String, Path> byName = new LinkedHashMap<>();
        for (Resource resource : resourceSet.getResources()) {
            URI uri = resource.getURI();
            if (uri != null && uri.isFile()) {
                Path file = Path.of(uri.toFileString());
                byName.put(file.getFileName().toString(), file); // keyed by name so relative same-dir hrefs resolve
            }
        }
        byName.putIfAbsent(source.getFileName().toString(), source); // the primary, even if it defines no EPackage yet
        return byName;
    }

    /** A stable per-source subdirectory name: the file stem plus a hash of the absolute source path. */
    private static String subdirFor(Path source) {
        String name = source.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String safe = stem.replaceAll("[^A-Za-z0-9_.-]", "_");
        return safe + "-" + Integer.toHexString(source.toString().hashCode());
    }

    private void writeAll(Set<String> paths) {
        try {
            Files.createDirectories(directory);
            Files.write(listFile, List.copyOf(paths));
        } catch (IOException unwritable) {
            // best-effort — an unwritable location loses the memory of registered metamodels, nothing more
        }
    }
}
