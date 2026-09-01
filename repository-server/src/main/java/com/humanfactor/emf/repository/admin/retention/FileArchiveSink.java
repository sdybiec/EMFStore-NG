package com.humanfactor.emf.repository.admin.retention;

import com.humanfactor.emf.repository.server.codec.VersionCodec;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The durable {@link ArchiveSink} (production-readiness PROD-09): one file per pruned version under
 * {@code <root>/<project>/<versionId>.vv}, written through the <b>same {@link VersionCodec} the live store
 * uses</b>. Point {@code vellum.retention.archive.dir} at a mounted object-storage bucket, a WORM volume or an
 * NFS export and a prune becomes archive-then-delete rather than delete.
 *
 * <p>Until this existed the wired sink was {@link ArchiveSink#DISCARD}. That is not a small gap dressed up:
 * {@code RetentionExecutor} <em>calls</em> the sink before every removal, audits an archive-then-delete, and
 * the archive half discarded — so the audit trail recorded cold storage that did not happen.
 *
 * <h2>Why it shares the store's codec, and why that is the load-bearing decision</h2>
 * The obvious implementation writes the version in some plain, self-contained form so the archive is readable
 * without the server. It also <b>silently defeats PROD-10</b>. Encryption at rest exists so that destroying a
 * tenant's key erases its history; if the archive holds plaintext, every pruned version is a copy of that
 * history sitting outside the reach of the shred, and a "crypto-shredded" tenant is recoverable from cold
 * storage by anyone who can read a directory. Two rows that are individually correct combine into a claim that
 * is false.
 *
 * <p>So the archive holds exactly the bytes the {@code versions} table held. With encryption at rest on, that
 * is ciphertext sealed with the tenant's key, and a shred makes the archive as unreadable as the live store —
 * which is the property {@link #restore} is unable to work around and
 * {@code FileArchiveSinkTest#aShreddedTenantsArchiveCannotBeRestored} pins. With encryption off the archive is
 * plaintext, because the live store was too; the archive is never weaker <em>or stronger</em> than what it
 * replaced.
 *
 * <h2>Durability</h2>
 * Each file is written to a {@code .tmp} sibling and atomically moved into place, so a crash cannot leave a
 * half-written archive that {@code RetentionExecutor} has already treated as a successful archive and deleted
 * the original for. A failure to write throws, and because the executor archives <em>before</em> it removes,
 * the version stays in the live store.
 *
 * <p>Writing an archive for a version that is already archived overwrites it rather than failing: a prune that
 * is retried after a partial failure must be able to make progress, and the bytes are the same either way.
 */
public final class FileArchiveSink implements ArchiveSink {

    private static final String SUFFIX = ".vv";

    private final Path root;
    private final VersionCodec codec;

    public FileArchiveSink(Path root, VersionCodec codec) {
        this.root = root;
        this.codec = codec;
    }

    @Override
    public void archive(String projectId, Version version) {
        Path dir = root.resolve(safe(projectId));
        Path file = dir.resolve(safe(version.id().value()) + SUFFIX);
        Path tmp = dir.resolve(safe(version.id().value()) + SUFFIX + ".tmp");
        try {
            Files.createDirectories(dir);
            Files.write(tmp, codec.encode(projectId, version));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            // Thrown, not swallowed: RetentionExecutor archives before it removes, so failing here is what
            // keeps the version in the live store rather than deleting it into nothing.
            throw new UncheckedIOException("archiving " + projectId + "/" + version.id().value()
                    + " to " + file + " failed; the version was NOT removed from the live store", e);
        }
    }

    /**
     * Reads an archived version back. Throws if it is not archived, and throws from the codec if the bytes
     * cannot be opened — which is the correct outcome for a crypto-shredded tenant and not a fault here.
     */
    public Version restore(String projectId, VersionId id) {
        Path file = root.resolve(safe(projectId)).resolve(safe(id.value()) + SUFFIX);
        try {
            return codec.decode(projectId, Files.readAllBytes(file));
        } catch (IOException e) {
            throw new UncheckedIOException("no archived version at " + file, e);
        }
    }

    /** Whether a specific version is archived — a cheap existence check that does not decode. */
    public boolean contains(String projectId, VersionId id) {
        return Files.isRegularFile(root.resolve(safe(projectId)).resolve(safe(id.value()) + SUFFIX));
    }

    /** The version ids archived for a project, in no particular order (empty if none). */
    public List<String> archivedFor(String projectId) {
        Path dir = root.resolve(safe(projectId));
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        try (var entries = Files.list(dir)) {
            entries.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(SUFFIX))
                    .forEach(n -> ids.add(n.substring(0, n.length() - SUFFIX.length())));
        } catch (IOException e) {
            throw new UncheckedIOException("listing the archive of " + projectId + " failed", e);
        }
        return ids;
    }

    /**
     * Maps an id to one path segment. Project ids and version ids are server-issued, but they reach this class
     * as strings and this class turns strings into filesystem paths — so anything that is not plainly safe is
     * escaped rather than trusted. A {@code ..} or a {@code /} arriving here would otherwise write outside the
     * archive root, which is a arbitrary-file-write from a naming convention.
     */
    private static String safe(String id) {
        StringBuilder out = new StringBuilder(id.length());
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean plain = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_';
            if (plain) {
                out.append(c);
            } else {
                out.append('%').append(String.format(Locale.ROOT, "%02x", (int) c));
            }
        }
        return out.toString();
    }
}
