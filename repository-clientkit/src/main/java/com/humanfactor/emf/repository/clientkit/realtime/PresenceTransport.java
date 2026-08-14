package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import java.util.List;
import java.util.function.Consumer;

/**
 * The seam that carries {@linkplain PresenceFrame presence} to and from the server (design note
 * {@code presence-websocket-channel.md}) — the presence analog of {@link RemoteCommitNotifier}. It keeps the client
 * presence model ({@link PresenceRegistry}) and the RCP surface independent of how presence travels: the production
 * binding is a WebSocket over the gateway (Phase&nbsp;3); tests and headless callers use an in-memory double.
 *
 * <p>Opening a channel begins delivery of the project's {@code present} snapshots to {@code onPresence} — a full,
 * authoritative peer list on every change, which a caller typically hands straight to
 * {@link PresenceRegistry#replace(String, List)}. The returned {@link PresenceChannel} both announces the local
 * user's position and, when closed, withdraws it. Snapshots may arrive on any thread; the RCP marshals onto the UI.
 */
public interface PresenceTransport {

    /**
     * Open a presence channel for {@code projectId}, delivering each incoming peer snapshot to {@code onPresence}.
     * The authenticated user's identity is supplied by the transport binding (from the session), never by the caller.
     */
    PresenceChannel open(String projectId, Consumer<List<Presence>> onPresence);
}
