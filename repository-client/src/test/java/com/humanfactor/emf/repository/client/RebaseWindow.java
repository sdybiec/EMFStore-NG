package com.humanfactor.emf.repository.client;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Leaves a log directory exactly as a power loss between a rebase's rename and the rest of it leaves it.
 *
 * <p>{@code FilePendingLog.rebase} renames the staged log into place, then writes the header sidecar, then retires the
 * stamp in the swapped file. A cut after the rename leaves the <b>old sidecar</b> and the stamp <b>still live</b>. The
 * tests that need that state build it after the fact: run the whole rebase, then put both back. Putting back only the
 * sidecar was enough until the rebase began retiring its own stamp (2026-12-08); now it would build a state no crash
 * can produce, a retired stamp beside a stale sidecar.
 */
final class RebaseWindow {

    private RebaseWindow() {
    }

    static void cutAfterTheRename(Path dir, byte[] sidecarBeforeTheRebase) throws IOException {
        Files.write(dir.resolve("header"), sidecarBeforeTheRebase);
        try (RandomAccessFile log = new RandomAccessFile(dir.resolve("pending.log").toFile(), "rw")) {
            int marker = log.readInt();
            int live = marker == -5 ? -4 : marker == -2 ? -1 : marker; // retired back to live, whichever format
            log.seek(0);
            log.writeInt(live);
        }
    }
}
