package com.humanfactor.emf.repository.editsession;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.List;

/**
 * The neutral editing surface a hosted {@code EditSession} exposes to a view — the create/set/delete gestures a
 * {@link ViewCommand} routes into the session (spec §3.2). It is the <b>core-side</b> slice of the client SDK's
 * change recorder ({@code client.ApiChangeRecorder} implements it): lifting just this surface into the shared
 * vocabulary lets the server-hosted session and the view protocol depend on it without depending on the client
 * SDK, so ADR 0001's {@code repository-server} never induces a {@code server → client} cycle.
 */
public interface SessionEditor {

    void create(ModelElement element);

    void delete(ModelElementId id);

    void setAttribute(ModelElementId id, String feature, Object newValue);

    void setSingleReference(ModelElementId id, String feature, ModelElementId newTarget);

    void addToReference(ModelElementId id, String feature, int index, List<ModelElementId> values);

    void removeFromReference(ModelElementId id, String feature, ModelElementId value);

    void moveReference(ModelElementId id, String feature, ModelElementId value, int newIndex);

    void beginComposite();

    void endComposite();
}
