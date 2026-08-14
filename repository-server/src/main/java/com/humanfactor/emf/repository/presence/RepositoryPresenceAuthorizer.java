package com.humanfactor.emf.repository.presence;

import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import java.util.Objects;

/**
 * The production {@link PresenceAuthorizer} (design note {@code presence-websocket-channel.md}): READ-gates a presence
 * subscription with the very same check the version-event stream uses — resolve the session and require READ on the
 * project via {@link SecuredRepositoryService#headOf}. It maps the two rejections to the {@link Decision} the
 * handshake needs:
 *
 * <ul>
 *   <li>a missing/expired/invalid session → {@link Outcome#UNAUTHENTICATED} (401, the client re-authenticates);</li>
 *   <li>a valid session without READ → {@link Outcome#DENIED} (403, the client stops — a revoked READ sticks);</li>
 *   <li>READ granted → {@link Outcome#AUTHORIZED} with the session's authenticated username (never a client value).</li>
 * </ul>
 */
public final class RepositoryPresenceAuthorizer implements PresenceAuthorizer {

    private final SecuredRepositoryService secured;
    private final SessionManager sessions;

    public RepositoryPresenceAuthorizer(SecuredRepositoryService secured, SessionManager sessions) {
        this.secured = Objects.requireNonNull(secured, "secured");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
    }

    @Override
    public Decision authorize(String sessionId, String projectId) {
        if (sessionId == null || sessionId.isEmpty()) {
            return Decision.unauthenticated();
        }
        SessionId sid = new SessionId(sessionId);
        try {
            secured.headOf(sid, projectId, Branch.DEFAULT); // resolves the session and requires READ on the project
            return Decision.authorized(sessions.resolve(sid).username()); // session is valid — resolve won't throw
        } catch (AuthenticationException noSessionOrExpired) {
            return Decision.unauthenticated();
        } catch (AccessDeniedException noRead) {
            return Decision.denied();
        }
    }
}
