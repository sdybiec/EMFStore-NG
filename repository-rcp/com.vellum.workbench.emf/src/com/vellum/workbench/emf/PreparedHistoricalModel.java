package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.version.VersionId;
import org.eclipse.emf.ecore.xmi.XMIResource;

/**
 * A historical version materialized off the UI thread by {@link ReflectiveModelEditor#materializeHistorical} and
 * handed to the editor through {@link ReflectiveModelEditorInput} — the read-only counterpart of
 * {@link PreparedLiveModel}.
 *
 * <p>The expensive part of Open Version is a {@code checkoutVersion} <b>round trip</b>: the server materializes the
 * point-in-time {@code Project} and sends it back. That used to happen inside the editor's {@code init}, which is
 * why {@code ReflectiveModelEditor#init} was on {@code display-thread-transport-calls.txt} — a server read on the
 * display thread, with an editor opening on top of it. The handler now runs it under a progress dialog and the
 * editor adopts the result.
 *
 * <p>Unlike {@link PreparedLiveModel} this is <b>required</b>, not an optimization: {@code initHistorical} refuses an
 * input that does not carry one, because the alternative is the inline fetch this exists to remove. The editor is a
 * viewer over history, not a fetcher of it.
 *
 * @param projectId the project the snapshot was read from (guards against adopting a mismatched handoff)
 * @param version   the version it is a snapshot of (guarded for the same reason, and the identity that matters here)
 * @param resource  the EMF resource built from the snapshot's domain, ready to show read-only
 */
public record PreparedHistoricalModel(String projectId, VersionId version, XMIResource resource) {
}
