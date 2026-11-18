package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/**
 * Default managed-store impl: the on-disk layout of spec §5.1. The registry is a small text file;
 * per-project state (header + pending.log via {@link ProjectSpace}, plus {@code state.snap} here)
 * lives under each handle's {@code stateDir}. Nothing secret is ever written (spec §13.2).
 */
public final class FilesystemWorkspaceStore implements WorkspaceStore {

    private static final String REGISTRY = "workspace.registry";
    private static final String SNAP = "state.snap";
    private static final String TAB = "\t";

    private final Path root;

    public FilesystemWorkspaceStore(Path root) { this.root = root; }

    public Path root() { return root; }

    // ---------------- registry ----------------

    @Override public Workspace load() {
        Path file = root.resolve(REGISTRY);
        Workspace ws = new Workspace(root.getFileName() == null ? "workspace" : root.getFileName().toString(), this);
        if (!Files.exists(file)) return ws;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank()) continue;
                String[] f = line.split(TAB, -1);
                switch (f[0]) {
                    case "SERVER" -> ws.addServer(new ServerInfo(f[1], f[2], Integer.parseInt(f[3]),
                            Protocol.valueOf(f[4]), f[5]));
                    case "HANDLE" -> ws.addHandle(new ProjectSpaceHandle(f[1], f[2],
                            f[3].isEmpty() ? null : new ServerRef(f[3]), // empty origin ⇒ a LOCAL (never-shared) project
                            f[4].isEmpty() ? null : VersionId.of(f[4]), f[5])); // f[5] is the opaque slot key
                    case "SESSION" -> ws.addSession(new UserSession(new ServerRef(f[1]), f[2],
                            null, Instant.parse(f[3]))); // token deliberately null — re-login at sync
                    default -> { /* header line or unknown — ignore */ }
                }
            }
            return ws;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read workspace registry", e);
        }
    }

    @Override public void persist(Workspace workspace) {
        List<String> lines = new ArrayList<>();
        lines.add(String.join(TAB, "vellum-workspace", "1", workspace.workspaceId()));
        for (ServerInfo s : workspace.servers()) {
            lines.add(String.join(TAB, "SERVER", s.id(), s.host(), Integer.toString(s.port()),
                    s.protocol().name(), s.repository() == null ? "" : s.repository()));
        }
        for (ProjectSpaceHandle h : workspace.projectSpaces()) {
            lines.add(String.join(TAB, "HANDLE", h.projectId(), h.localName(),
                    h.origin() == null ? "" : h.origin().serverId(), // LOCAL (never-shared) handles have no origin
                    h.baseVersion() == null ? "" : h.baseVersion().value(), h.stateKey()));
        }
        for (UserSession u : workspace.sessions()) {
            // non-secret metadata only: NO SessionId token (spec §13.2)
            lines.add(String.join(TAB, "SESSION", u.server().serverId(), u.username(), u.expiresAt().toString()));
        }
        try {
            Files.createDirectories(root);
            Path tmp = root.resolve(REGISTRY + ".tmp");
            Files.write(tmp, lines, StandardCharsets.UTF_8);
            Files.move(tmp, root.resolve(REGISTRY), ATOMIC_MOVE, REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write workspace registry", e);
        }
    }

    // ---------------- materialized snapshots ----------------

    @Override public void writeSnapshot(String stateKey, Project baseState) {
        // Stream the project element-by-element (WireCodec), not Java serialization. The old ObjectOutputStream form
        // kept a handle table referencing the whole graph and recursed by graph depth, so a large model's snapshot
        // took a ~2x-plus memory peak and risked a StackOverflowError — a materialize that could crash the workbench.
        // The streaming form holds one element at a time and has bounded stack. baseState is already a fresh base
        // copy (WorkspaceLocator.baseStateOf), so no defensive copy is needed and none is made.
        Path stateDir = Path.of(stateKey); // the opaque slot key is an absolute directory path in this store
        try {
            Files.createDirectories(stateDir);
            Path tmp = stateDir.resolve(SNAP + ".tmp");
            try (OutputStream out = Files.newOutputStream(tmp)) {
                WireCodec.writeProjectStream(baseState, out);
            }
            Files.move(tmp, stateDir.resolve(SNAP), ATOMIC_MOVE, REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write state snapshot at " + stateDir, e);
        }
    }

    @Override public Optional<Project> readSnapshot(String stateKey) {
        Path stateDir = Path.of(stateKey);
        Path file = stateDir.resolve(SNAP);
        if (!Files.exists(file)) return Optional.empty();
        try (BufferedInputStream in = new BufferedInputStream(Files.newInputStream(file))) {
            // A snapshot written before the streaming format was Java-serialized (stream magic 0xACED). That format
            // is no longer read: deserializing an arbitrary object graph with ObjectInputStream had unbounded memory
            // and stack cost and is a standing security risk, and it can fail in ways that leave no clean trace. A
            // workspace holds no data worth migrating through it, so reject it with an actionable message instead —
            // the project is re-checked-out to get a fresh (streaming) snapshot.
            in.mark(16);
            int b0 = in.read();
            int b1 = in.read();
            in.reset();
            if ((b0 & 0xFF) == 0xAC && (b1 & 0xFF) == 0xED) {
                throw new IllegalStateException("The saved state for this project is in an old, unsupported format "
                        + "(serialized objects). Remove the project from the workspace and check it out again. ["
                        + stateDir + "]");
            }
            return Optional.of(WireCodec.readProjectStream(in));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read state snapshot at " + stateDir, e);
        }
    }

    /**
     * Allocates a directory for one replica, derived from its <b>local name</b> and never shared with another.
     *
     * <p>Two things this has to survive, both learned the hard way:
     *
     * <ul>
     *   <li><b>Two checkouts of one project.</b> Keyed on the project id, they collided — the second opened a second
     *       pending log on the first one's file. That is an {@code AccessDeniedException} on Windows and silent loss
     *       of the first replica's pending edits on Linux.</li>
     *   <li><b>A name that is not a filename.</b> A local name is user-supplied and may hold {@code : \ ? *}, a
     *       trailing dot, or be {@code CON} — every one of which is legal on Linux and refused by Windows. Sanitised
     *       here rather than discovered there.</li>
     * </ul>
     *
     * <p>If the derived directory is already taken — a replica renamed away from this name still owns its slot — a
     * numeric suffix is appended rather than the slot reused. Allocation, not derivation: the key that comes back is
     * persisted in the handle and never recomputed.
     */
    @Override public String projectSlot(String projectId, String localName) {
        Path projects = root.resolve("projects");
        String base = safeName(localName == null || localName.isBlank() ? projectId : localName);
        Path candidate = projects.resolve(base);
        for (int n = 2; Files.exists(candidate); n++) {
            candidate = projects.resolve(base + "-" + n);
        }
        return candidate.toString();
    }

    /** Device names Windows refuses as a path segment; all of them ordinary directory names on Linux. */
    private static final java.util.Set<String> RESERVED = java.util.Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    /** A user-supplied name reduced to something every platform accepts as one path segment. */
    static String safeName(String name) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < name.length() && out.length() < 80; i++) {
            char c = name.charAt(i);
            out.append(c < 0x20 || "<>:\"/\\|?*".indexOf(c) >= 0 ? '_' : c);
        }
        // Windows silently strips a trailing dot or space from a path segment, so a name ending in one would
        // resolve to a *different* directory than the key says. Trim rather than let the OS do it quietly.
        while (out.length() > 0 && (out.charAt(out.length() - 1) == '.' || out.charAt(out.length() - 1) == ' ')) {
            out.setLength(out.length() - 1);
        }
        String safe = out.isEmpty() ? "project" : out.toString();
        // A device name is reserved with any extension too ("CON.txt" is CON), so the test is on the stem.
        int dot = safe.indexOf('.');
        String stem = (dot < 0 ? safe : safe.substring(0, dot)).toUpperCase(java.util.Locale.ROOT);
        return RESERVED.contains(stem) ? safe + "_" : safe;
    }

    /** Recursively delete one replica's state directory (snapshot + pending log). Best-effort: ignores I/O errors. */
    @Override public void deleteProject(String stateKey) {
        Path dir = Path.of(stateKey);
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> tree = Files.walk(dir)) {
            tree.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // best-effort: a locked file leaves harmless orphan state; the registry drop is authoritative
                }
            });
        } catch (IOException ignored) {
            // best-effort walk
        }
    }

    @Override public void enableDurability(ProjectSpace space, ProjectSpaceHandle handle) {
        space.enableDurability(Path.of(handle.stateKey())); // the slot key is this store's on-disk directory
    }

    @Override public ProjectSpace open(ProjectSpaceHandle handle) {
        return open(handle, ProjectProjection.NEUTRAL);
    }

    @Override public ProjectSpace open(ProjectSpaceHandle handle, ProjectProjection projection) {
        Project base = readSnapshot(handle.stateKey()).orElseThrow(() -> new IllegalStateException(
                "no state.snap for " + handle.localName() + "; an offline open requires a materialized "
                        + "snapshot (check the project out online first)"));
        // Projected before the replay, so the pending log replays onto the form the space keeps (ProjectProjection).
        return ProjectSpace.recover(Path.of(handle.stateKey()), projection.project(base));
    }
}
