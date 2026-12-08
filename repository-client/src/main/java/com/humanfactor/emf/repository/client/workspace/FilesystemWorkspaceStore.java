package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.BaseSnapshotStaging;
import com.humanfactor.emf.repository.client.PendingLog;
import com.humanfactor.emf.repository.client.PendingLogHeader;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.UnreadablePendingLogStampException;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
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
    /** A base snapshot written ahead of the log's commit point; see {@link BaseSnapshotStaging}. */
    private static final String STAGED = SNAP + ".staged";
    /**
     * Opens a snapshot file that says which version it is the base of: {@code "VBS1"}, then the version, the stage's
     * commit token and batch digest, then the {@code WireCodec} project stream. A file without it is a snapshot from
     * before 2026-12-08, read as before and paired with nothing.
     */
    private static final int VERSIONED = 0x56425331;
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
        writeSnapshot(stateKey, baseState, null);
    }

    /**
     * Writes the snapshot labelled with the version it is the base of — unless the snapshot on disk already is that
     * version's, which after a staged sync it always is: the space promoted it before the SDK got here, and writing
     * a large model a second time to say the same thing is the cost staging would otherwise have added.
     */
    @Override public void writeSnapshot(String stateKey, Project baseState, VersionId version) {
        // Stream the project element-by-element (WireCodec), not Java serialization. The old ObjectOutputStream form
        // kept a handle table referencing the whole graph and recursed by graph depth, so a large model's snapshot
        // took a ~2x-plus memory peak and risked a StackOverflowError — a materialize that could crash the workbench.
        // The streaming form holds one element at a time and has bounded stack. baseState is already a fresh base
        // copy (WorkspaceLocator.baseStateOf), so no defensive copy is needed and none is made.
        Path stateDir = Path.of(stateKey); // the opaque slot key is an absolute directory path in this store
        try {
            if (version != null) {
                SnapHead current = readHead(stateDir.resolve(SNAP));
                if (current != null && version.equals(current.version())) {
                    return;
                }
            }
            Files.createDirectories(stateDir);
            writeSnapFile(stateDir, SNAP, baseState, version, null, 0);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write state snapshot at " + stateDir, e);
        }
    }

    /** A snapshot file's head: its version (null if unlabelled), and for a stage the token and batch digest. */
    private record SnapHead(VersionId version, String token, int digest) { }

    /**
     * Writes {@code name} through a temporary file that is forced to disk before the rename, so the file is whole
     * the moment the name exists. The old write did not force: a rename can reach the disk before the data it names.
     */
    private static void writeSnapFile(Path dir, String name, Project base, VersionId version, String token,
                                      int digest) throws IOException {
        Path tmp = dir.resolve(name + ".tmp");
        try (FileOutputStream file = new FileOutputStream(tmp.toFile())) {
            DataOutputStream head = new DataOutputStream(file); // unbuffered: these bytes are in the file, in order
            head.writeInt(VERSIONED);
            head.writeUTF(version == null ? "" : version.value());
            head.writeBoolean(token != null);
            head.writeUTF(token == null ? "" : token);
            head.writeInt(digest);
            head.flush();
            WireCodec.writeProjectStream(base, file);
            file.getChannel().force(true);
        }
        Files.move(tmp, dir.resolve(name), ATOMIC_MOVE, REPLACE_EXISTING);
    }

    /** The head of a snapshot file, or null when there is no such file. An unlabelled snapshot has a null version. */
    private static SnapHead readHead(Path file) throws IOException {
        if (!Files.exists(file)) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            if (Files.size(file) < Integer.BYTES || in.readInt() != VERSIONED) {
                return new SnapHead(null, null, 0);
            }
            String version = in.readUTF();
            boolean hasToken = in.readBoolean();
            String token = in.readUTF();
            int digest = in.readInt();
            return new SnapHead(version.isEmpty() ? null : VersionId.of(version), hasToken ? token : null, digest);
        }
    }

    /** CRC-32 of a batch's wire form: what a stage records, and what recovery recomputes from the log to match it. */
    private static int digest(List<AbstractOperation> batch) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(java.nio.ByteBuffer.allocate(Integer.BYTES).putInt(batch.size()).array());
        for (AbstractOperation operation : batch) {
            byte[] bytes = WireCodec.encodeOpBinary(operation);
            crc.update(java.nio.ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
            crc.update(bytes);
        }
        return (int) crc.getValue();
    }

    /** Where a space opened or made durable by this store stages its base snapshot ahead of each log move. */
    private static BaseSnapshotStaging stagingIn(Path dir) {
        return new BaseSnapshotStaging() {
            @Override public void stage(VersionId version, Project base, List<AbstractOperation> batch, String token) {
                try {
                    writeSnapFile(dir, STAGED, base, version, token, digest(batch));
                } catch (IOException e) {
                    throw new UncheckedIOException("cannot stage base snapshot at " + dir, e);
                }
            }

            @Override public void promote(VersionId version) {
                try {
                    SnapHead staged = readHead(dir.resolve(STAGED));
                    if (staged != null && version.equals(staged.version())) {
                        Files.move(dir.resolve(STAGED), dir.resolve(SNAP), ATOMIC_MOVE, REPLACE_EXISTING);
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException("cannot promote staged base snapshot at " + dir, e);
                }
            }
        };
    }

    @Override public Optional<Project> readSnapshot(String stateKey) {
        Path stateDir = Path.of(stateKey);
        Path file = stateDir.resolve(SNAP);
        if (!Files.exists(file)) return Optional.empty();
        try (BufferedInputStream in = new BufferedInputStream(Files.newInputStream(file))) {
            in.mark(16);
            if (new DataInputStream(in).readInt() == VERSIONED) {
                DataInputStream head = new DataInputStream(in);
                head.readUTF();     // version — read by readHead, not needed for the content
                head.readBoolean(); // a stage's token flag
                head.readUTF();     // and token
                head.readInt();     // and batch digest
                return Optional.of(WireCodec.readProjectStream(in));
            }
            in.reset();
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
        space.stageBaseSnapshotsThrough(stagingIn(Path.of(handle.stateKey())));
    }

    @Override public ProjectSpace open(ProjectSpaceHandle handle) {
        return open(handle, ProjectProjection.NEUTRAL);
    }

    /**
     * Reopens a replica: settles any base snapshot a crash left staged, repairs a damaged log stamp from it, checks
     * that the snapshot and the log name the same version, and replays the log onto the snapshot.
     *
     * <h2>Settling a stage</h2>
     * A stage is written before the log moves and promoted after. One left on disk means the crash came in between,
     * and the log says which side of its commit point: if the log names the stage's version the move happened and the
     * stage is promoted, otherwise it never did and the stage is dropped. Either way the snapshot and the log agree
     * afterwards, which is the property a sync cut short used to break.
     *
     * <h2>Repairing a damaged stamp</h2>
     * A live stamp means a rebase's rename landed and its sidecar write or stamp retirement did not, so the log's
     * base version is in the stamp alone — and the stage is the one other durable copy of it, written just before
     * the rename. The stage is trusted for this only when its batch digest matches the log on disk, which is what
     * shows the stage was written for <em>this</em> log rather than for one whose rename never happened. Then the
     * header is rewritten from the stage — version and commit token — and recovery proceeds. Without a matching
     * stage the {@link UnreadablePendingLogStampException} stands, because nothing else on disk knows the answer.
     */
    @Override public ProjectSpace open(ProjectSpaceHandle handle, ProjectProjection projection) {
        Path dir = Path.of(handle.stateKey());
        if (!Files.exists(dir.resolve(SNAP)) && !Files.exists(dir.resolve(STAGED))) {
            throw new IllegalStateException("no state.snap for " + handle.localName() + "; an offline open requires a "
                    + "materialized snapshot (check the project out online first)");
        }
        PendingLog log = PendingLog.inDirectory(dir);
        try {
            SnapHead staged = readHead(dir.resolve(STAGED));
            PendingLogHeader header;
            try {
                header = log.readHeader();
            } catch (UnreadablePendingLogStampException damaged) {
                if (staged == null || staged.version() == null || staged.digest() != digest(log.readAll())) {
                    throw damaged;
                }
                log.writeHeader(handle.projectId(), staged.version(), staged.token()); // retires the damaged stamp
                header = log.readHeader();
            }
            if (staged != null) {
                if (staged.version() != null && staged.version().equals(header.baseVersion())) {
                    // Finish the interrupted rebase before promoting: write the sidecar it did not get to and retire
                    // its stamp. Left live, the stamp would outlast the stage that can repair it, and a stamp
                    // damaged later would be refused with nothing left to say what it named.
                    log.writeHeader(handle.projectId(), header.baseVersion(), header.commitToken());
                    Files.move(dir.resolve(STAGED), dir.resolve(SNAP), ATOMIC_MOVE, REPLACE_EXISTING);
                } else {
                    Files.deleteIfExists(dir.resolve(STAGED)); // its commit point never came
                }
            }
            SnapHead snap = readHead(dir.resolve(SNAP));
            if (snap != null && snap.version() != null && header.baseVersion() != null
                    && !snap.version().equals(header.baseVersion())) {
                throw new IllegalStateException("cannot open " + handle.localName() + ": its base snapshot is "
                        + snap.version() + " and its pending log is based on " + header.baseVersion() + ". "
                        + "Replaying one onto the other would label old content with a newer version, and the "
                        + "replica would never receive the changes in between. Check the project out again. ["
                        + dir + "]");
            }
            Project base = readSnapshot(handle.stateKey()).orElseThrow(() -> new IllegalStateException(
                    "no state.snap for " + handle.localName() + "; an offline open requires a materialized "
                            + "snapshot (check the project out online first)"));
            // Projected before the replay, so the pending log replays onto the form the space keeps (ProjectProjection).
            ProjectSpace space = ProjectSpace.recover(log, projection.project(base));
            space.stageBaseSnapshotsThrough(stagingIn(dir));
            return space;
        } catch (IOException e) {
            log.close();
            throw new UncheckedIOException("cannot open project state at " + dir, e);
        } catch (RuntimeException e) {
            log.close();
            throw e;
        }
    }
}
