package com.humanfactor.emf.repository.transport.hessian;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient;

/**
 * A remote stub must override <b>every</b> method of the interface it stands in for — the defaults included.
 *
 * <h2>Why this is a test and not a convention</h2>
 * {@code commit(…, CommitToken)} is a {@code default} on {@link RepositoryEndpoint}: a convenience so an endpoint
 * with no {@code CommitTokenStore} need not say that it simply commits. {@link HessianRpcClient} inherited it,
 * and a concrete class resolves an inherited default <em>locally</em> — so the call never reached the wire, the
 * idempotency token was discarded on the client's own stack, and exactly-once (spec §14.3) was at-least-once
 * over this transport with nothing failing anywhere to say so. The compiler is content: the method exists, it is
 * public, it returns the right type, and it does the wrong thing.
 *
 * <p>Nothing about writing {@code endpoint.commit(…, token)} looks like reaching for something that is not there,
 * which is why the whole Hessian suite went past it. So the guard is structural rather than behavioural: a new
 * default on {@code RepositoryEndpoint} fails here, on the build that adds it, rather than becoming another
 * capability this transport quietly declines to carry.
 *
 * <p>It does not apply to the dynamic proxies ({@code ProjectManagementEndpoint}, {@code MetamodelEndpoint}):
 * Java routes a default method on a proxy through its {@code InvocationHandler}, so those marshal it. The trap is
 * specific to a hand-written stub, and this is the only one.
 */
class HessianRpcClientSurfaceTest {

    @Test
    void theRpcStubOverridesEveryMethodOfTheInterfaceItStandsInFor() {
        List<Method> unimplemented = java.util.Arrays.stream(RepositoryEndpoint.class.getMethods())
                .filter(m -> !Modifier.isStatic(m.getModifiers()))
                .filter(m -> !declaredBy(HessianRpcClient.class, m))
                .toList();

        assertTrue(unimplemented.isEmpty(),
                "HessianRpcClient inherits " + unimplemented + " rather than overriding it. An inherited default "
                        + "runs on the client and never reaches the server, so whatever that method promises is "
                        + "silently unavailable over Hessian RPC — which is exactly how the commit idempotency "
                        + "token came to be dropped. Override it and delegate to the proxy.");
    }

    private static boolean declaredBy(Class<?> type, Method method) {
        try {
            type.getDeclaredMethod(method.getName(), method.getParameterTypes());
            return true;
        } catch (NoSuchMethodException absent) {
            return false;
        }
    }
}
