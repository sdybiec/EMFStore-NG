package com.humanfactor.emf.repository.editsession;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;

/**
 * The neutral checked-out-model surface a hosted {@code EditSession} drives — the {@code client.ProjectSpace}
 * slice the session needs (its model, base version, and pending-operation log), lifted into the shared
 * vocabulary so the server-hosted session depends on the contract rather than the client SDK (ADR 0001). The
 * client SDK's {@code ProjectSpace} implements it; the broader SDK surface (durability, recovery, commit tokens)
 * is a Tier A concern that stays in the client and is deliberately absent here.
 */
public interface EditSessionSpace {

    Project project();

    VersionId baseVersion();

    void setBaseVersion(VersionId baseVersion);

    void record(AbstractOperation operation);

    List<AbstractOperation> pendingOperations();

    boolean hasPendingOperations();

    void clearPending();

    void onChange(Runnable listener);
}
