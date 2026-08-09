package com.humanfactor.emf.repository.gateway;

import java.util.Map;

/** A framework-agnostic response from the {@link RepositoryGateway} (spec §3.2). */
public record GatewayResponse(int status, Map<String, Object> body) {

    public GatewayResponse {
        body = body == null ? Map.of() : Map.copyOf(body);
    }

    public static GatewayResponse ok(Map<String, Object> body) {
        return new GatewayResponse(200, body);
    }

    public static GatewayResponse error(int status, String message) {
        return new GatewayResponse(status, Map.of("error", message));
    }
}
