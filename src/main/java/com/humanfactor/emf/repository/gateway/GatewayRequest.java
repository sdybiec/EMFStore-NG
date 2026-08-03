package com.humanfactor.emf.repository.gateway;

import java.util.Map;

/**
 * A framework-agnostic request into the {@link RepositoryGateway} (spec §3.2). A concrete
 * HTTP binding (e.g. a servlet or a WebSocket handler) adapts real requests to this shape.
 */
public record GatewayRequest(String method, String path, Map<String, String> query,
                             String sessionId, Map<String, Object> body) {

    public GatewayRequest {
        query = query == null ? Map.of() : Map.copyOf(query);
        body = body == null ? Map.of() : Map.copyOf(body);
    }

    public static GatewayRequest get(String path, String sessionId, Map<String, String> query) {
        return new GatewayRequest("GET", path, query, sessionId, Map.of());
    }

    public static GatewayRequest post(String path, String sessionId, Map<String, Object> body) {
        return new GatewayRequest("POST", path, Map.of(), sessionId, body);
    }
}
