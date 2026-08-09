package com.humanfactor.emf.repository.editsession;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A JSON-able render of a hosted edit session (spec §3.2): its key, base version, dirty flag, last update
 * outcome, and the authoritative server-side model. It is the render half of the browser-view wire contract —
 * the {@code EditViewProtocol} produces it in-process and the JSON transport (server serializes, client
 * reconstructs) carries it — so it is <b>shared vocabulary</b>: it lives at the neutral {@code editsession} level
 * (ADR 0001's {@code repository-core}) rather than nested in the server-side protocol, which both the transport
 * server and the transport client would otherwise have to reach into across the module cut.
 */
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
