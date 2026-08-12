package com.humanfactor.emf.repository.clientkit.server;

import java.util.Objects;

/**
 * The pure reconciliation decision for a {@link LocalServerRecord} found at start-up (drill-down
 * {@code vellum-rcp-local-server-and-acl.md} §A.10.4). Given whether the recorded pid is alive and whether the
 * running process was confirmed to be <em>our</em> server (identity — §A.10.3), it chooses one of:
 *
 * <ul>
 *   <li>{@link Action#STALE} — the pid is dead, or alive but unconfirmed (a recycled pid): delete the record,
 *       never kill anything;</li>
 *   <li>{@link Action#REAP} — a confirmed, ephemeral orphan: stop it and start clean;</li>
 *   <li>{@link Action#ADOPT} — a confirmed, persistent orphan: reconnect to preserve its durable state.</li>
 * </ul>
 *
 * No process, socket, or Eclipse types — the app binding supplies the liveness and identity facts.
 */
public final class OrphanPolicy {

    private OrphanPolicy() {
    }

    public enum Action {
        STALE,
        REAP,
        ADOPT
    }

    public static Action decide(LocalServerRecord record, boolean pidAlive, boolean identityConfirmed) {
        Objects.requireNonNull(record, "record");
        if (!pidAlive || !identityConfirmed) {
            return Action.STALE;
        }
        return record.persistent() ? Action.ADOPT : Action.REAP;
    }
}
