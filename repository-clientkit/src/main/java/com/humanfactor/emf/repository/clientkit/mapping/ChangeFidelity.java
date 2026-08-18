package com.humanfactor.emf.repository.clientkit.mapping;

/**
 * How a {@link MetamodelBinding} captures edits as operations (ADR 0011) — the two fidelities the change-recording
 * backends fall into (spec §5.4).
 */
public enum ChangeFidelity {

    /**
     * A {@link com.humanfactor.emf.repository.client.ChangeRecorder} observes the framework's own edit events and
     * appends operations as they happen — the high-fidelity path (EMF's {@code NotificationChangeRecorder}). Such a
     * binding offers a recorder from {@link MetamodelBinding#liveRecorder}.
     */
    LIVE_RECORDER,

    /**
     * No live edit stream is available, so the operations are derived by diffing the neutral projection of the model
     * before and after a batch of edits — {@code toProject(before)} vs {@code toProject(after)} (the JSON-LD path).
     */
    SNAPSHOT_DIFF
}
