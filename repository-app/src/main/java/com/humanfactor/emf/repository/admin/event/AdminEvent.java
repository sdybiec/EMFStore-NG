package com.humanfactor.emf.repository.admin.event;

/**
 * A hint that some admin state changed (production-readiness PROD-18 follow-on; design note admin-operator-ui):
 * an operator drained a node, cancelled a campaign, or changed a tenant's lifecycle. Like a {@code VersionEvent},
 * it is a <b>pointer, not the truth</b> — a console that receives one re-fetches the authoritative state
 * ({@code nodeReadiness} / {@code listJobs} / {@code tenantStatus}), so a lost or coalesced event is reconciled
 * by the next pull and correctness never depends on delivery.
 *
 * @param kind   which view is affected — {@code "node"}, {@code "job"}, or {@code "tenant"}
 * @param action what happened — {@code "drain"}, {@code "cancel"}, {@code "suspend"}, …
 * @param target the subject — a node label, a job id, or a tenant id
 */
public record AdminEvent(String kind, String action, String target) {
}
