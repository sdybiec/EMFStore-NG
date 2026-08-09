package com.humanfactor.emf.repository.gateway;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.history.OperationStats;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.Session;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Framework-agnostic REST/JSON gateway over the secured service (spec §3.2), the enabler
 * for non-JVM/browser clients (Tiers B/C). It exposes read and login routes here — the
 * data source for the read-only web console. A concrete HTTP server adapts requests to
 * {@link GatewayRequest} and serializes {@link GatewayResponse} bodies to JSON.
 *
 * <p>Browser-based editing (Tier B) is a v1 non-goal (spec §1.2).
 */
public final class RepositoryGateway {

    private final SecuredRepositoryService server;
    private final SessionManager sessions;

    public RepositoryGateway(SecuredRepositoryService server, SessionManager sessions) {
        this.server = server;
        this.sessions = sessions;
    }

    public GatewayResponse handle(GatewayRequest request) {
        try {
            String[] p = request.path().replaceAll("^/|/$", "").split("/");
            if (request.method().equals("POST") && match(p, "login")) {
                return login(request);
            }
            if (request.method().equals("GET") && p.length == 3 && p[0].equals("projects")) {
                String projectId = p[1];
                SessionId sid = requireSession(request);
                return switch (p[2]) {
                    case "branches" -> branches(sid, projectId);
                    case "history" -> history(sid, projectId, request.query().getOrDefault("branch", Branch.DEFAULT));
                    case "head" -> head(sid, projectId, request.query().getOrDefault("branch", Branch.DEFAULT));
                    default -> GatewayResponse.error(404, "no such resource");
                };
            }
            return GatewayResponse.error(404, "no route: " + request.method() + " " + request.path());
        } catch (AuthenticationException e) {
            return GatewayResponse.error(401, e.getMessage());
        } catch (AccessDeniedException e) {
            return GatewayResponse.error(403, e.getMessage());
        } catch (IllegalArgumentException e) {
            return GatewayResponse.error(404, e.getMessage());
        } catch (RuntimeException e) {
            return GatewayResponse.error(400, e.getMessage());
        }
    }

    private GatewayResponse login(GatewayRequest request) {
        String user = String.valueOf(request.body().get("username"));
        String password = String.valueOf(request.body().get("password"));
        Session s = sessions.login(new Credentials(user, password));
        return GatewayResponse.ok(Map.of("sessionId", s.id().value(), "username", s.username()));
    }

    private GatewayResponse branches(SessionId sid, String projectId) {
        List<String> names = server.getBranches(sid, projectId).stream().map(Branch::name).toList();
        return GatewayResponse.ok(Map.of("branches", names));
    }

    private GatewayResponse history(SessionId sid, String projectId, String branch) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Version v : server.getHistory(sid, projectId, branch)) {
            LogMessage lm = v.changePackage().logMessage();
            rows.add(Map.of(
                    "id", v.id().value(),
                    "branch", v.branch(),
                    "author", lm.author(),
                    "message", lm.message(),
                    "operations", OperationStats.summarize(v.changePackage().operations()).primitives()));
        }
        return GatewayResponse.ok(Map.of("versions", rows));
    }

    private GatewayResponse head(SessionId sid, String projectId, String branch) {
        return GatewayResponse.ok(Map.of("version", server.headOf(sid, projectId, branch).value(), "branch", branch));
    }

    private SessionId requireSession(GatewayRequest request) {
        if (request.sessionId() == null) {
            throw new AuthenticationException("missing session");
        }
        return new SessionId(request.sessionId());
    }

    private static boolean match(String[] path, String single) {
        return path.length == 1 && path[0].equals(single);
    }
}
