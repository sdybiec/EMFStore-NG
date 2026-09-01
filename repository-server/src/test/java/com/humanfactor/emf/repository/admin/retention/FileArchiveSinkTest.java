package com.humanfactor.emf.repository.admin.retention;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.crypto.CipherException;
import com.humanfactor.emf.repository.crypto.TenantKeyring;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.codec.EncryptingVersionCodec;
import com.humanfactor.emf.repository.server.codec.VersionCodec;
import com.humanfactor.emf.repository.server.crypto.DerivedTenantKeyring;
import com.humanfactor.emf.repository.server.crypto.InMemoryTenantKeySalts;
import com.humanfactor.emf.repository.server.crypto.ShreddedTenantException;
import com.humanfactor.emf.repository.server.crypto.TenantKeySalts;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The durable archive sink PROD-09's cold-storage bullet claimed and the launcher did not have — it wired
 * {@link ArchiveSink#DISCARD}, so every prune audited an archive-then-delete whose archive half discarded.
 *
 * <p>Most of what follows is ordinary (a version written can be read back, a failure to write throws rather
 * than letting the executor delete into nothing). The test that decides whether this class is correct is
 * {@link #aShreddedTenantsArchiveCannotBeRestored}, and it is about a different row.
 *
 * <p><b>The archive is where two done rows can quietly contradict each other.</b> PROD-10 says a tenant is
 * erased by destroying its key; PROD-09 says pruned history is preserved in cold storage. Write the archive in
 * any plain, self-contained form — the obvious implementation, and the one that makes the archive readable
 * without the server — and every pruned version becomes a plaintext copy of the tenant's history outside the
 * reach of the shred. Both rows still read as done. The erasure is a fiction, and the thing that makes it one
 * is a helpful-looking design decision in a different component.
 *
 * <p>So the sink writes through the store's own codec and holds exactly what the store held. The archive is
 * never weaker than the live store, and — {@link #withoutEncryptionTheArchiveIsPlaintextJustAsTheStoreWas}
 * pins the other direction — never gratuitously stronger either.
 */
class FileArchiveSinkTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.EPOCH, "seed");
    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final byte[] MASTER = "archive-test-master".getBytes(StandardCharsets.UTF_8);

    /** One version carrying a distinctive string, so a plaintext probe over the archive file can find it. */
    private static Version version(String title) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(BOOK, "Book"));
        return new Version(VersionId.of("v-" + title), "trunk", 1, VersionId.of("v-root"), null,
                new ChangePackage(List.of(new AttributeOperation(BOOK, "title", null, title)), LOG), null);
    }

    // ---- the ordinary half ------------------------------------------------------------------------------

    @Test
    void anArchivedVersionCanBeReadBack(@TempDir Path root) {
        FileArchiveSink sink = new FileArchiveSink(root, new BinaryVersionCodec());
        Version v = version("confidential");

        sink.archive("lib", v);

        assertTrue(sink.contains("lib", v.id()), "the archive does not report the version it just wrote");
        Version restored = sink.restore("lib", v.id());
        assertEquals(v.id(), restored.id());
        assertEquals(v.sequence(), restored.sequence());
        assertEquals(1, restored.changePackage().operations().size(),
                "the archived change package came back empty, so the archive preserves an id and not history");
    }

    @Test
    void archivingIsPerProjectAndListable(@TempDir Path root) {
        FileArchiveSink sink = new FileArchiveSink(root, new BinaryVersionCodec());
        sink.archive("lib", version("a"));
        sink.archive("lib", version("b"));
        sink.archive("other", version("c"));

        assertEquals(2, sink.archivedFor("lib").size(), sink.archivedFor("lib").toString());
        assertEquals(1, sink.archivedFor("other").size());
        assertEquals(List.of(), sink.archivedFor("never-pruned"),
                "an unknown project should list empty rather than throw");
    }

    /** Re-archiving overwrites, so a prune retried after a partial failure can make progress. */
    @Test
    void archivingTheSameVersionTwiceIsIdempotent(@TempDir Path root) {
        FileArchiveSink sink = new FileArchiveSink(root, new BinaryVersionCodec());
        Version v = version("a");
        sink.archive("lib", v);
        sink.archive("lib", v);
        assertEquals(1, sink.archivedFor("lib").size());
    }

    /**
     * A write that cannot succeed throws. This is what keeps {@code RetentionExecutor}'s archive-then-delete
     * ordering meaningful: it archives first and removes second, so a sink that swallowed an IO failure would
     * turn "archive then delete" into "delete" at exactly the moment cold storage was unavailable.
     */
    @Test
    void aFailedWriteThrowsRatherThanReportingSuccess(@TempDir Path root) throws IOException {
        // A regular file where the project's directory needs to be, so createDirectories cannot succeed.
        Files.writeString(root.resolve("lib"), "not a directory");
        FileArchiveSink sink = new FileArchiveSink(root, new BinaryVersionCodec());

        assertThrows(UncheckedIOException.class, () -> sink.archive("lib", version("a")),
                "the sink reported success on a write it could not perform; the executor would then delete "
                        + "the version from the live store with nothing archived");
    }

    /** Ids become one path segment: a project id containing a separator must not escape the archive root. */
    @Test
    void idsThatLookLikePathsStayInsideTheRoot(@TempDir Path root) {
        FileArchiveSink sink = new FileArchiveSink(root, new BinaryVersionCodec());
        sink.archive("../escape", version("a"));

        assertFalse(Files.exists(root.getParent().resolve("escape")),
                "a project id containing '..' wrote outside the archive root: an id is being used as a path");
        assertTrue(sink.contains("../escape", VersionId.of("v-a")),
                "the escaped id is not readable back under the same name, so the mapping is not a mapping");
    }

    // ---- the half that decides whether PROD-10 survives PROD-09 ------------------------------------------

    /**
     * <b>The load-bearing test.</b> Archive a version from an encrypted store, crypto-shred the tenant, and the
     * archive must be as unreadable as the live store. Fails the moment the archive is written in any form the
     * tenant's key does not gate — at which point "destroying the key erases the tenant" is false for every
     * version retention ever pruned, and nothing in either row would say so.
     */
    @Test
    void aShreddedTenantsArchiveCannotBeRestored(@TempDir Path root) {
        TenantKeySalts salts = new InMemoryTenantKeySalts();
        DerivedTenantKeyring keyring = new DerivedTenantKeyring(MASTER, salts);
        VersionCodec encrypting = new EncryptingVersionCodec(
                new BinaryVersionCodec(), keyring, projectId -> "acme");
        FileArchiveSink sink = new FileArchiveSink(root, encrypting);

        Version v = version("confidential");
        sink.archive("acmeDocs", v);
        assertEquals(v.id(), sink.restore("acmeDocs", v.id()).id(),
                "the archive is not readable before the shred, so its unreadability after proves nothing");

        keyring.shred("acme");

        assertThrows(CipherException.class, () -> sink.restore("acmeDocs", v.id()),
                "a crypto-shredded tenant's pruned history is still restorable from cold storage: the archive "
                        + "is a recovery path around the shred, and PROD-10's erasure claim is false");
        assertTrue(sink.contains("acmeDocs", v.id()),
                "the file was deleted, which is not what is being claimed here -- the ciphertext stays and the "
                        + "key to it is gone, exactly as in the live store");
    }

    /** ...and the ciphertext really is ciphertext: the archived bytes do not contain the known plaintext. */
    @Test
    void anEncryptedStoresArchiveHoldsCiphertext(@TempDir Path root) throws IOException {
        TenantKeyring keyring = new DerivedTenantKeyring(MASTER, new InMemoryTenantKeySalts());
        FileArchiveSink sink = new FileArchiveSink(root,
                new EncryptingVersionCodec(new BinaryVersionCodec(), keyring, projectId -> "acme"));

        sink.archive("acmeDocs", version("confidential"));

        assertFalse(archiveContains(root, "confidential"),
                "the committed value is readable in the archive file: the archive is holding plaintext even "
                        + "though the store held ciphertext");
    }

    /**
     * The control for the test above, and the statement of the rule in the other direction: with encryption
     * off the archive IS plaintext, because the live store was. Without this the ciphertext assertion could
     * pass on a probe that cannot see plaintext at all.
     */
    @Test
    void withoutEncryptionTheArchiveIsPlaintextJustAsTheStoreWas(@TempDir Path root) throws IOException {
        new FileArchiveSink(root, new BinaryVersionCodec()).archive("lib", version("confidential"));

        assertTrue(archiveContains(root, "confidential"),
                "the probe cannot find a known value even with encryption off, so it is incapable of detecting "
                        + "plaintext and the ciphertext assertion above is vacuous");
    }

    /** A shred is permanent for the archive too: a fresh keyring over the same salt store cannot open it. */
    @Test
    void aShredOutlivesTheProcessForTheArchiveAsWell(@TempDir Path root) {
        TenantKeySalts salts = new InMemoryTenantKeySalts();
        VersionCodec before = new EncryptingVersionCodec(
                new BinaryVersionCodec(), new DerivedTenantKeyring(MASTER, salts), projectId -> "acme");
        Version v = version("confidential");
        new FileArchiveSink(root, before).archive("acmeDocs", v);

        new DerivedTenantKeyring(MASTER, salts).shred("acme");

        // A brand-new keyring, the same master secret, the same salt store: the tombstone still refuses.
        VersionCodec after = new EncryptingVersionCodec(
                new BinaryVersionCodec(), new DerivedTenantKeyring(MASTER, salts), projectId -> "acme");
        assertThrows(ShreddedTenantException.class,
                () -> new FileArchiveSink(root, after).restore("acmeDocs", v.id()),
                "a restart re-derived a key that opens the archive of a shredded tenant");
    }

    /** Whether {@code needle} appears in any archived file — the plaintext probe. */
    private static boolean archiveContains(Path root, String needle) throws IOException {
        byte[] target = needle.getBytes(StandardCharsets.UTF_8);
        try (var files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).anyMatch(p -> {
                try {
                    return indexOf(Files.readAllBytes(p), target) >= 0;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
