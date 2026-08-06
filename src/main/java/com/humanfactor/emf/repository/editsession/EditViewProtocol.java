package com.humanfactor.emf.repository.editsession;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The thin browser-view protocol over an {@link EditSessionHost} (spec §3.2, build-out step 3): the last
 * net-new surface of Tier B. It is <b>framework-agnostic</b> — like {@code gateway/RepositoryGateway} it deals
 * in JSON-able values, so a concrete WebSocket/HTTP server just moves bytes. Two directions:
 *
 * <ul>
 *   <li><b>Dispatch</b> (view → server): {@link #dispatch} routes a {@link ViewCommand} into the session's
 *       recorder, then re-renders — the view sends gestures, not model state.</li>
 *   <li><b>Render</b> (server → view): every call returns a {@link ViewSnapshot} — the authoritative
 *       server-side model projected to JSON. The view holds no model; it renders the snapshot.</li>
 * </ul>
 *
 * <p>The live channel is {@link #subscribe}, which maps a session's {@link SessionEvent}s to JSON for the
 * transport to push; the view re-pulls via {@link #render} (or {@link #update}) on each hint. The session — one
 * per view, owned by the host — is the single source of truth.
 */
public final class EditViewProtocol {

    private final EditSessionHost host;

    public EditViewProtocol(EditSessionHost host) {
        this.host = host;
    }

    /** A JSON-able render of a session: its key, base version, dirty flag, last update outcome, and the model. */
    public record ViewSnapshot(String sessionKey, String baseVersion, boolean hasPending, String outcome,
                               Map<String, Object> model) {
        public Map<String, Object> toJson() {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("sessionKey", sessionKey);
            json.put("baseVersion", baseVersion);
            json.put("hasPending", hasPending);
            if (outcome != null) {
                json.put("outcome", outcome);
            }
            json.put("model", model);
            return json;
        }
    }

    /** Opens (or reattaches) the view's session on the default branch and returns its initial render. */
    public ViewSnapshot open(String viewKey, SessionId auth, String projectId) {
        return render(host.open(viewKey, auth, projectId), null);
    }

    /** Opens (or reattaches) the view's session on {@code branch} and returns its initial render. */
    public ViewSnapshot open(String viewKey, SessionId auth, String projectId, String branch) {
        return render(host.open(viewKey, auth, projectId, branch), null);
    }

    /** Applies one edit gesture to the session and returns the re-rendered authoritative state. */
    public ViewSnapshot dispatch(String viewKey, ViewCommand command) {
        EditSession session = require(viewKey);
        command.applyTo(session.editor());
        return render(session, null);
    }

    /** Applies a sequence of gestures (e.g. a grouped user action) and renders once at the end. */
    public ViewSnapshot dispatch(String viewKey, List<ViewCommand> commands) {
        EditSession session = require(viewKey);
        for (ViewCommand command : commands) {
            command.applyTo(session.editor());
        }
        return render(session, null);
    }

    /** Commits the session's pending edits and returns the render at the new base. */
    public ViewSnapshot commit(String viewKey, LogMessage log) {
        EditSession session = require(viewKey);
        session.commit(log);
        return render(session, null);
    }

    /** Reconciles the session with the branch head and returns the render, tagged with the outcome. */
    public ViewSnapshot update(String viewKey) {
        EditSession session = require(viewKey);
        EditSession.UpdateOutcome outcome = session.update();
        return render(session, outcome.name());
    }

    /** The current render of the view's session. */
    public ViewSnapshot render(String viewKey) {
        return render(require(viewKey), null);
    }

    /**
     * Subscribes the view's live channel: the session's {@link SessionEvent}s, each encoded to a JSON map, are
     * handed to {@code jsonSink} for the transport to push. The view re-pulls via {@link #render}/{@link #update}
     * on each hint. Returns the {@link EditSession.Subscription} to unsubscribe.
     */
    public EditSession.Subscription subscribe(String viewKey, Consumer<Map<String, Object>> jsonSink) {
        return require(viewKey).subscribe(event -> jsonSink.accept(encodeEvent(event)));
    }

    /** Closes the view's session (discarding uncommitted edits). */
    public boolean close(String viewKey) {
        return host.close(viewKey);
    }

    /** Encodes a {@link SessionEvent} as a JSON-able map for the transport. */
    public static Map<String, Object> encodeEvent(SessionEvent event) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("sessionKey", event.sessionKey());
        json.put("kind", event.kind().name());
        json.put("head", event.head() == null ? null : event.head().value());
        return json;
    }

    // ---- helpers ---------------------------------------------------------------

    private ViewSnapshot render(EditSession session, String outcome) {
        VersionId base = session.baseVersion();
        return new ViewSnapshot(session.key(), base == null ? null : base.value(),
                session.hasPendingOperations(), outcome, WireCodec.encodeProject(session.project()));
    }

    private EditSession require(String viewKey) {
        EditSession session = host.get(viewKey);
        if (session == null) {
            throw new IllegalArgumentException("no open view session: " + viewKey);
        }
        return session;
    }
}
