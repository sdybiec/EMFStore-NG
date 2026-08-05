package com.humanfactor.emf.repository.resilience;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;

/**
 * A hot-swappable {@link SSLContext} holder for <b>TLS certificate rotation without downtime</b>
 * (production-readiness PROD-12). The server binds an {@link #httpsConfigurator() HttpsConfigurator} that
 * reads the <i>current</i> context on every new connection, so an operator rotating a cert (a renewed
 * Let's Encrypt cert, a re-issued internal CA leaf) calls {@link #reload} and the next connections present the
 * new certificate — existing connections finish undisturbed, no restart.
 */
public final class ReloadableSslContext {

    private volatile SSLContext current;

    public ReloadableSslContext(SSLContext initial) {
        if (initial == null) {
            throw new IllegalArgumentException("initial SSLContext must not be null");
        }
        this.current = initial;
    }

    /** The context presented to new connections right now. */
    public SSLContext current() {
        return current;
    }

    /** Swaps in a freshly-loaded context (e.g. from a rotated keystore); new connections use it immediately. */
    public void reload(SSLContext next) {
        if (next == null) {
            throw new IllegalArgumentException("reloaded SSLContext must not be null");
        }
        this.current = next;
    }

    /**
     * An {@link HttpsConfigurator} that configures each connection from the <i>live</i> context, so a
     * {@link #reload} takes effect on the very next handshake. Hand this to {@code HttpsServer.setHttpsConfigurator}.
     */
    public HttpsConfigurator httpsConfigurator() {
        return new HttpsConfigurator(current) {
            @Override
            public void configure(HttpsParameters params) {
                SSLContext live = current;                       // read the volatile, live context
                SSLParameters sslParams = live.getDefaultSSLParameters();
                params.setSSLParameters(sslParams);
            }
        };
    }
}
