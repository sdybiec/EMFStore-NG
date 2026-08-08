package com.humanfactor.emf.repository.resilience;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * A hot-swappable {@link SSLContext} holder for <b>TLS certificate rotation without downtime</b>
 * (production-readiness PROD-12). The server binds an {@link #httpsConfigurator() HttpsConfigurator} that
 * reads the <i>current</i> context on every new connection, so an operator rotating a cert (a renewed
 * Let's Encrypt cert, a re-issued internal CA leaf) calls {@link #reload} and the next connections present the
 * new certificate — existing connections finish undisturbed, no restart.
 */
public final class ReloadableSslContext {

    private volatile SSLContext current;
    private final List<Consumer<SSLContext>> listeners = new CopyOnWriteArrayList<>();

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
        for (Consumer<SSLContext> listener : listeners) {
            listener.accept(next); // let a non-JDK provider (Jetty's SslContextFactory) hot-swap its context too
        }
    }

    /**
     * Registers a listener invoked with the new context on each {@link #reload}. The JDK server reads the live
     * context per-handshake via {@link #httpsConfigurator()} and needs no listener; a provider that caches its
     * context (Jetty's {@code SslContextFactory}) registers here so rotation is automatic on it as well.
     */
    public void onReload(Consumer<SSLContext> listener) {
        listeners.add(listener);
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
