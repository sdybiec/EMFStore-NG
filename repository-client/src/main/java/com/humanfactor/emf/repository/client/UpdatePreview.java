package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;

/**
 * A read-only preview of an update (spec §7.2): the incoming operations that {@link SynchronizationController#update()}
 * would apply, computed the same way — {@code canonize(getChanges(base, head))} — so the preview is exactly the
 * span the apply uses. Advisory only: {@code update()} re-fetches head and is authoritative, so if head advanced
 * between preview and apply the apply integrates the current span (or reports a conflict).
 *
 * @param base     the local base version at preview time
 * @param head     the server head at preview time ({@code == base} when up to date)
 * @param incoming the canonized incoming operations spanning {@code base → head}
 */
public record UpdatePreview(VersionId base, VersionId head, List<AbstractOperation> incoming) {

    public UpdatePreview {
        incoming = List.copyOf(incoming);
    }

    /** Nothing to apply — the local base already matches the server head. */
    public boolean isUpToDate() {
        return incoming.isEmpty();
    }
}
