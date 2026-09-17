package com.humanfactor.emf.repository.client;

import java.nio.file.Path;

/**
 * Thrown when a pending log is about to be replaced by a rename while <b>another live handle in this process</b>
 * still holds it — two {@code ProjectSpace}s open on one workspace directory.
 *
 * <h2>Why this is an error and not a warning</h2>
 * On Windows the rename is already refused, with an {@code AccessDeniedException} that names the file and nothing
 * about who holds it. On POSIX it succeeds, and that success is the worse outcome: the replaced file is unlinked
 * while the other holder's descriptor stays on it, so from that instant the second space appends to a file no one
 * will ever read and reads back the batch from before the swap. Two views of one project diverge silently, and the
 * work recorded through the stale one is gone at the next restart. {@code SilentDivergenceAfterARenameTest}
 * demonstrates that loss against the raw log, which is the evidence for preferring a thrown exception to it.
 *
 * <p>So this does not make a working program fail. It makes a program that was already broken say so, on the
 * platform where the breakage is invisible, at the instant it happens rather than on someone's Windows machine
 * days later.
 *
 * <h2>What the message carries</h2>
 * The other holder's <em>opening</em> stack, as the cause. Finding that site is the expensive part — the class was
 * diagnosed three times and each round found only the holders that happened to be followed by a rename, because a
 * failure at the rename says where the rename is and nothing about where the handle came from.
 *
 * <h2>Host-only, like the store that throws it</h2>
 * It names a {@link Path}, so {@code BrowserSourceClosureTest} refuses it in the transpile closure and it is
 * stripped alongside {@code FilePendingLog} and {@code DurablePendingLog}. That is the right classification rather
 * than a concession to a guard: the condition is a rename over an open descriptor, and a browser store swaps an
 * IndexedDB/OPFS record with neither. A portable exception here would be a name with no thrower on the other side.
 */
@com.humanfactor.emf.repository.GwtIncompatible // filesystem impl — stripped from the browser transpile
public final class PendingLogHeldElsewhereException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    /** Transient because a {@code Path} is not serializable; {@link #getMessage()} already names it. */
    private final transient Path log;

    PendingLogHeldElsewhereException(Path log, String operation, int holders, Throwable openedAt) {
        super("cannot " + operation + " " + log + ": " + holders + " other live handle(s) in this process still "
                + "hold that file.\n"
                + "Two ProjectSpaces are open on one workspace directory. On Windows this rename throws "
                + "AccessDeniedException; on Linux it would succeed and strand the other holder on an unlinked "
                + "file, where its appends are lost and its reads answer from before the swap.\n"
                + "Close the space that is not in use — ProjectSpace.close(), or WorkspaceSdk.close() for a space "
                + "the SDK holds. If this models a RESTART, close the pre-restart session first: a process that "
                + "dies has its handles released by the OS, so leaving it open models a crash no real client can "
                + "have.\nThe cause below is where the other handle was opened.", openedAt);
        this.log = log;
    }

    /** The pending log that could not be replaced. Null on an instance that came back over a wire. */
    public Path log() {
        return log;
    }
}
