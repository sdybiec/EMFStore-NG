package com.humanfactor.emf.repository.transport.hessian.client;

import com.humanfactor.emf.repository.transport.TransportException;

import com.caucho.hessian.client.HessianProxyFactory;
import com.caucho.hessian.io.SerializerFactory;
import java.net.MalformedURLException;
import java.net.URI;

/**
 * Builds the Hessian interface proxies the client stubs are made of — one place, because there is a bug here
 * worth fixing once rather than in every stub that appears as the RPC surface grows.
 */
final class HessianProxies {

    /** Hessian's own default connect/read timeouts are unbounded-ish; these are the stubs' historical values. */
    private static final long CONNECT_TIMEOUT_MILLIS = 5_000;
    private static final long READ_TIMEOUT_MILLIS = 30_000;

    private HessianProxies() {
    }

    static <T> T create(Class<T> api, URI endpoint, SerializerFactory serializers,
                        JavaNetHessianConnectionFactory connections) {
        HessianProxyFactory factory = new HessianProxyFactory();
        factory.setSerializerFactory(serializers); // domain serializers + type-allowlist guard
        factory.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
        factory.setReadTimeout(READ_TIMEOUT_MILLIS);
        factory.setConnectionFactory(connections);
        // Send the argument-count-mangled method name (commit__7) rather than the bare one.
        //
        // Off by default, and off means every overload on a route collides: Hessian's skeleton registers the
        // bare name for the first method of that name it scans and the client sends the bare name for all of
        // them, so one overload is dispatched onto another. Adding the token-carrying commit to the sync route
        // reproduced this immediately — plain six-argument commits started failing to decode, because the server
        // was running the seven-argument method against six arguments. The skeleton registers the mangled names
        // as well, so turning this on costs nothing and makes an overload mean what it says.
        factory.setOverloadEnabled(true);

        // Force Hessian's lazy connection-factory initialisation onto this (single) constructing thread.
        //
        // HessianProxyFactory.getConnectionFactory() in hessian 4.0.66 is an unsynchronized lazy init over a
        // non-volatile field, and it publishes the factory *before* wiring it:
        //
        //     if (_connFactory == null) {
        //         _connFactory = createHessianConnectionFactory();   // visible to other threads from here
        //         _connFactory.setHessianProxyFactory(this);         // ... but only wired here
        //     }
        //
        // A proxy created here is then shared by callers, so two threads making their first calls concurrently
        // can race that window: the second reads a non-null factory whose _proxyFactory is still null and dies
        // in HessianURLConnectionFactory.open with an NPE on getConnectTimeout(). Completing the initialisation
        // before the proxy escapes closes the window — no other thread can observe the half-built state, because
        // no other thread has the proxy yet.
        factory.getConnectionFactory();
        try {
            return api.cast(factory.create(api, endpoint.toString()));
        } catch (MalformedURLException e) {
            throw new TransportException("bad Hessian RPC endpoint " + endpoint, e);
        }
    }
}
